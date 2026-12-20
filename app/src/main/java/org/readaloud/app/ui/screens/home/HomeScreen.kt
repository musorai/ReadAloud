package org.readaloud.app.ui.screens.home

import androidx.compose.material.icons.filled.MoreVert
import org.readaloud.app.domain.model.ShelfItem
import org.readaloud.app.ui.screens.discovery.RatingSourceFilters
import org.readaloud.app.ui.screens.discovery.fromRatingSource
import org.readaloud.app.util.catching
import org.readaloud.app.ui.components.SeriesLink
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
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
import org.readaloud.app.domain.model.ContinueItem
import org.readaloud.app.domain.model.Shelf
import org.readaloud.app.domain.model.ShelfState
import org.readaloud.app.domain.model.ShelfType
import org.readaloud.app.domain.model.isPublished
import org.readaloud.app.ui.components.BookCard
import org.readaloud.app.ui.components.BookCover
import kotlinx.coroutines.launch

object HomeTags {
    const val EMPTY = "home.empty"
    const val BROWSE_BUTTON = "home.browseButton"
    const val SHELF_SECTION = "home.shelfSection"
    const val SHELF_LOADING = "home.shelfLoading"
    const val SHELF_RETRY = "home.shelfRetry"
    const val CARD = "home.card"
    const val SNACKBAR = "home.snackbar"
    // Discovery personalization (discovery design section 1).
    const val INTEREST_INVITATION = "home.interestInvitation"
    const val INTEREST_SHEET = "home.interestSheet"
    const val INTEREST_CHIP = "home.interestChip"
    const val INTEREST_SAVE = "home.interestSave"
    const val INTEREST_SKIP = "home.interestSkip"
    const val GENRE_LANE = "home.genreLane"
    const val GENRE_CHIP = "home.genreChip"
    const val SEE_ALL = "home.seeAll"
}

/**
 * Home tab (Phase 11 shelf redesign): a vertical stack of horizontal lanes built
 * from [HomeViewModel.shelves], each rendered with the shared [BookCard]. The old
 * hero card is gone; the mini-player (shown on Home) is the control surface for the
 * current book, and each card carries an explicit resume action. Per-lane state is
 * independent so one failed remote lane never hides the others. A cold start with
 * nothing to show falls back to a discovery prompt.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onBookClick: (Book) -> Unit,
    onResumeBook: (ContinueItem) -> Unit,
    onOpenPlayer: (bookId: String, source: String) -> Unit,
    onBrowseClick: () -> Unit,
    onGenreClick: (genre: String) -> Unit = {},
    onSeriesGap: (String, String, Int) -> Unit = { _, _, _ -> },
    onListenAgain: () -> Unit = {},
    onProfiles: () -> Unit = {},
    onProfilePicks: (String) -> Unit = {},
    onSeeAll: (String) -> Unit = {},
    onChart: (String, org.readaloud.app.domain.model.PopularRanking.Measure) -> Unit = { _, _ -> },
    onExternalListingClick: (org.readaloud.app.domain.model.ExternalListing) -> Unit = {},
    onChartListing: (org.readaloud.app.domain.model.ShelfItem) -> Unit = {
        it.externalListing?.let(onExternalListingClick)
    },
    viewModel: HomeViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val skippedMessage = stringResource(R.string.home_skipped_series)
    val dismissedMessage = stringResource(R.string.rec_dismissed)
    val undoLabel = stringResource(R.string.home_skip_undo)
    val updated = stringResource(R.string.feedback_updated)
    val failed = stringResource(R.string.feedback_failed)
    val removedMessage = stringResource(R.string.home_removed)

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .testTag("home.shelves"),
                contentPadding = PaddingValues(vertical = 8.dp),
            ) {
                item(key = "manage_profiles") {
                    if (state.profiles.pinnedIds.isEmpty()) {
                        Text(stringResource(R.string.home_pin_profiles_hint),
                            modifier = Modifier.padding(horizontal = 16.dp),
                            style = MaterialTheme.typography.bodySmall)
                    }
                    FlowRow(Modifier.padding(horizontal = 12.dp)) {
                        TextButton(onClick = onProfiles, modifier = Modifier.testTag("home.profiles")) {
                            Text(stringResource(R.string.profiles_manage))
                        }
                        TextButton(onClick = onListenAgain, modifier = Modifier.testTag("home.listenAgain")) {
                            Text(stringResource(R.string.my_books_listen_again))
                        }
                        TextButton(onClick = viewModel::openInterestSheet) {
                            Text(stringResource(R.string.settings_discovery_edit_interests))
                        }
                    }
                }
                if (state.shelves.isEmpty()) {
                    item(key = "coldstart") {
                        ColdStartDiscovery(onBrowseClick = onBrowseClick)
                    }
                } else {
                    // The interests invitation (discovery design section 1):
                    // offered on Home while taste setup has never been shown;
                    // opening it is voluntary.
                    if (!state.interestSetupDone) {
                        item(key = "interest_invitation") {
                            InterestInvitation(
                                onOpen = viewModel::openInterestSheet,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                            )
                        }
                    }
                    items(state.shelves, key = { it.key }) { shelf ->
                        ShelfLane(
                            shelf = shelf,
                            profileItems = state.profileItems[shelf.profile?.id].orEmpty(),
                            ratingFilter = state.ratingFilters[shelf.profile?.id],
                            onRatingFilter = { source -> shelf.profile?.let { viewModel.filterRatings(it.id, source) } },
                            partial = state.partialCatalogue || state.partialAvailability || state.newReleasesError,
                            cardActions = { item ->
                                FeedbackMenu(item, state, item.feedbackKey() in state.hiddenFeedback) { action ->
                                    scope.launch {
                                        val undo = catching { viewModel.feedback(item, action) }.getOrNull()
                                        snackbarHostState.currentSnackbarData?.dismiss()
                                        if (undo == null) snackbarHostState.showSnackbar(failed)
                                        else if (snackbarHostState.showSnackbar(updated, undoLabel) == SnackbarResult.ActionPerformed) {
                                            catching { undo() }.onFailure { snackbarHostState.showSnackbar(failed) }
                                        }
                                    }
                                }
                            },
                            continueItems = state.continueItems,
                            onBookClick = onBookClick,
                            onResumeBook = onResumeBook,
                            onSeeAll = onSeeAll,
                            onChart = onChart,
                            onChartListing = onChartListing,
                            onProfilePicks = onProfilePicks,
                            onListingClick = onExternalListingClick,
                            onSeriesGap = onSeriesGap,
                            // Continue-listing removal (design 2.1): the X
                            // overlay and the long-press menu are wired ONLY
                            // for the Continue Listening lane (the lane wires
                            // per-type actions today - same pattern as the
                            // skip). Undo semantics: a new removal replaces
                            // the in-flight snackbar, so only the MOST RECENT
                            // removal is snackbar-undoable; earlier removals
                            // are recoverable from the trash.
                            onRemoveItem = if (shelf.type == ShelfType.CONTINUE_LISTENING) {
                                { item ->
                                    viewModel.removeFromContinue(item.book!!)
                                    scope.launch {
                                        val result = snackbarHostState.showSnackbar(
                                            message = removedMessage,
                                            actionLabel = undoLabel,
                                        )
                                        if (result == SnackbarResult.ActionPerformed) {
                                            viewModel.undoRemoveFromContinue(item.book)
                                        }
                                    }
                                }
                            } else {
                                null
                            },
                            onRetry = when (shelf.type) {
                                ShelfType.CONTINUE_SERIES -> viewModel::onRetrySeriesLane
                                ShelfType.SAVED_SEARCH -> {
                                    val id = shelf.savedSearchId
                                    { if (id != null) viewModel.retrySavedSearch(id) }
                                }
                                else -> viewModel::onRetryNewReleases
                            },
                            onSkipItem = when (shelf.type) {
                                ShelfType.CONTINUE_SERIES, ShelfType.DISCOVERY_PROFILE -> {
                                    val isSeriesLane = shelf.type == ShelfType.CONTINUE_SERIES
                                    { item ->
                                        val seriesId = item.seriesId
                                        if (isSeriesLane && seriesId != null) {
                                            viewModel.skipSeries(seriesId)
                                            scope.launch {
                                                val result = snackbarHostState.showSnackbar(
                                                    message = skippedMessage,
                                                    actionLabel = undoLabel,
                                                )
                                                // Reversible by construction: the undo
                                                // action restores the row immediately.
                                                if (result == SnackbarResult.ActionPerformed) {
                                                    viewModel.undoSkipSeries(seriesId)
                                                }
                                            }
                                        } else if (!isSeriesLane && item.book != null) {
                                            // "Not interested": suppress and persist,
                                            // undoable at once via the snackbar.
                                            val key = "${item.book.source.name}:${item.book.id}"
                                            viewModel.dismissRecommendation(key)
                                            scope.launch {
                                                val result = snackbarHostState.showSnackbar(
                                                    message = dismissedMessage,
                                                    actionLabel = undoLabel,
                                                )
                                                if (result == SnackbarResult.ActionPerformed) {
                                                    viewModel.undoDismissRecommendation(key)
                                                }
                                            }
                                        }
                                    }
                                }
                                else -> null
                            },
                        )
                    }
                }
                // Explore Genres: a chip lane, not book cards - the genres
                // the resolved source can actually filter on. Hidden when the
                // source has no vocabulary.
                if ((state.exploreGenres.isNotEmpty() || state.exploreLoading) &&
                    "EXPLORE_GENRES" !in state.hiddenShelves
                ) {
                    item(key = "explore_genres") {
                        ExploreGenresLane(
                            genres = state.exploreGenres,
                            loading = state.exploreLoading,
                            onGenreClick = onGenreClick,
                        )
                    }
                }
            }
            if (state.showInterestSheet) {
                org.readaloud.app.ui.components.InterestSheet(
                    selected = state.interestGenres,
                    favourites = state.favourites,
                    onSave = viewModel::saveInterests,
                    onSkip = viewModel::skipInterestSetup,
                    onDismiss = viewModel::dismissInterestSheet,
                )
            }
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.testTag(HomeTags.SNACKBAR),
            )
        }
    }
}

/** The voluntary first-setup invitation (discovery design section 1). */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun InterestInvitation(onOpen: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.interests_invitation),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        TextButton(
            onClick = onOpen,
            modifier = Modifier.testTag(HomeTags.INTEREST_INVITATION),
        ) {
            Text(stringResource(R.string.interests_open))
        }
    }
}

/**
 * The interests sheet (discovery design section 1): localized genre chips
 * (canonical IDs from [DiscoveryGenres]), Save interests, and Skip on first
 * setup. Back/outside dismissal discards the draft without recording a
 * decision — the invitation re-offers.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun ShelfLane(
    shelf: Shelf,
    profileItems: List<ShelfItem>,
    ratingFilter: String?,
    onRatingFilter: (String?) -> Unit,
    partial: Boolean,
    cardActions: @Composable (ShelfItem) -> Unit,
    continueItems: List<ContinueItem>,
    onBookClick: (Book) -> Unit,
    onResumeBook: (ContinueItem) -> Unit,
    onRetry: () -> Unit,
    onSkipItem: ((org.readaloud.app.domain.model.ShelfItem) -> Unit)? = null,
    onRemoveItem: ((org.readaloud.app.domain.model.ShelfItem) -> Unit)? = null,
    onSeeAll: (String) -> Unit = {},
    onProfilePicks: (String) -> Unit,
    onChart: (String, org.readaloud.app.domain.model.PopularRanking.Measure) -> Unit,
    onChartListing: (org.readaloud.app.domain.model.ShelfItem) -> Unit,
    onListingClick: (org.readaloud.app.domain.model.ExternalListing) -> Unit = {},
    onSeriesGap: (String, String, Int) -> Unit,
) {
    var expanded by rememberSaveable(shelf.key) { mutableStateOf(false) }
    // Each source finishes independently. A keyed LazyRow would otherwise keep
    // the first arriving card in view even after higher-rated titles precede it.
    val topRated = shelf.profile?.kind == org.readaloud.app.domain.model.ProfileKind.TOP_RATED
    val firstRating = if (topRated) profileItems.fromRatingSource(ratingFilter).firstOrNull()?.feedbackKey() else null
    val rowState = androidx.compose.runtime.key(ratingFilter, firstRating) { rememberLazyListState() }
    val canExpand = shelf.items.size > 1 &&
        (shelf.type == ShelfType.CONTINUE_LISTENING || shelf.type == ShelfType.CONTINUE_SERIES)
    val expandedNow = canExpand && expanded
    Column(modifier = Modifier.padding(bottom = 8.dp)) {
        // Saved-search lanes carry the search name and a per-search tag suffix
        // so several pinned shelves never collide in tests or semantics.
        val tagSuffix = if (shelf.type == ShelfType.POPULAR) "" else (shelf.profile?.id ?: shelf.savedSearchId ?: shelf.chartMeasure?.name)?.let { ".$it" }.orEmpty()
        val profileTitle = shelf.profile?.let {
            org.readaloud.app.ui.screens.discovery.displayName(it, org.readaloud.app.ui.screens.discovery.profileLabels())
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = profileTitle ?: if (shelf.type == ShelfType.POPULAR) {
                    catalogueChartTitle(shelf)
                } else shelf.chartMeasure?.let {
                    stringResource(org.readaloud.app.ui.screens.discovery.chartTitle(it))
                } ?: shelf.titleOverride ?: stringResource(shelf.type.titleRes()),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier
                    .padding(start = 16.dp, top = 8.dp, bottom = 8.dp)
                    .weight(1f)
                    .testTag("${HomeTags.SHELF_SECTION}.${shelf.type.name}$tagSuffix"),
            )
            // "See all" opens the lane's full list (paginated feeds only).
            if (shelf.seeAll || canExpand) {
                TextButton(
                    onClick = {
                        when {
                            canExpand -> expanded = !expanded
                            shelf.chartMeasure != null && shelf.chartMarket != null ->
                                onChart(shelf.chartMarket, shelf.chartMeasure)
                            shelf.profile != null -> onProfilePicks(shelf.profile.id)
                            else -> onSeeAll(shelf.key)
                        }
                    },
                    modifier = Modifier
                        .padding(end = 8.dp)
                        .testTag("${HomeTags.SEE_ALL}.${shelf.type.name}$tagSuffix"),
                ) {
                    Text(stringResource(if (expandedNow) R.string.home_show_less else R.string.home_see_all))
                }
            }
        }
        shelf.chartMarket?.let { market ->
            Text(stringResource(if (market == "US") R.string.chart_market_us else R.string.chart_market_gb),
                Modifier.padding(start = 16.dp, bottom = 6.dp), style = MaterialTheme.typography.bodySmall)
        }
        if (topRated) {
            RatingSourceFilters(profileItems, ratingFilter, onRatingFilter, Modifier.padding(horizontal = 16.dp))
        }
        if (topRated || shelf.type == ShelfType.NATIVE_CHART ||
            shelf.profile?.kind == org.readaloud.app.domain.model.ProfileKind.BESTSELLERS
        ) {
            Text(stringResource(R.string.profile_top_order, org.readaloud.app.domain.model.PopularRanking.MIN_VOTES),
                Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp), style = MaterialTheme.typography.bodySmall)
        }
        if (partial && shelf.profile != null && shelf.profile.kind != org.readaloud.app.domain.model.ProfileKind.BESTSELLERS) {
            Text(stringResource(R.string.profile_incomplete), Modifier.padding(horizontal = 16.dp),
                style = MaterialTheme.typography.bodySmall)
        }
        when (shelf.state) {
            ShelfState.LOADING -> Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp)
                    .testTag("${HomeTags.SHELF_LOADING}.${shelf.type.name}"),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator()
            }
            ShelfState.ERROR -> Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                contentAlignment = Alignment.Center,
            ) {
                TextButton(
                    onClick = onRetry,
                    modifier = Modifier.testTag("${HomeTags.SHELF_RETRY}.${shelf.type.name}"),
                ) {
                    Text(stringResource(R.string.home_retry))
                }
            }
            ShelfState.EMPTY -> if (shelf.profile != null) {
                Text(stringResource(if (shelf.profile.kind == org.readaloud.app.domain.model.ProfileKind.BESTSELLERS)
                    R.string.profile_no_chart else R.string.profile_no_picks), Modifier.padding(horizontal = 16.dp))
            }
            ShelfState.SUCCESS -> {
                val visible = when {
                    ratingFilter != null -> profileItems.fromRatingSource(ratingFilter).take(10)
                    shelf.type == ShelfType.POPULAR -> shelf.items.take(10)
                    else -> shelf.items
                }
                val card: @Composable (org.readaloud.app.domain.model.ShelfItem) -> Unit = { item ->
                    val feedback: @Composable () -> Unit = {
                        if (shelf.type != ShelfType.CONTINUE_LISTENING && item.missingSeriesVolume == null) {
                            cardActions(item)
                        }
                    }
                    val external = item.externalListing
                    if (external != null) {
                        ExternalShelfCard(
                            possibleCopy = item.possibleCopy,
                            feedback = feedback,
                            listing = external,
                            measureLabelRes = item.reasonLabelRes,
                            showMissingRating = item.chartMeasure != null,
                            onClick = { if (item.chartMeasure != null) onChartListing(item) else onListingClick(external) },
                            modifier = Modifier.testTag(
                                "${HomeTags.CARD}.${shelf.type.name}$tagSuffix.EXT." +
                                    "${external.provider.name}.${external.listingId}",
                            ),
                        )
                    } else {
                        val book = item.book!!
                        // Tag includes the shelf type (and the saved-search id): the
                        // same book can appear in more than one lane.
                        val cardTag =
                            "${HomeTags.CARD}.${shelf.type.name}${tagSuffix}." +
                                "${book.source.name}.${book.id}"
                        BookCard(
                            item = item,
                            onClick = {
                                val missing = item.missingSeriesVolume
                                val seriesId = item.seriesId
                                val seriesName = item.seriesLabel
                                if (missing != null && seriesId != null && seriesName != null) {
                                    onSeriesGap(seriesId, seriesName, missing)
                                } else {
                                    onBookClick(book)
                                }
                            },
                            onResume = if (item.isResume) {
                                {
                                    // Resume needs the saved position, which lives on the
                                    // ContinueItem; look it up by book identity.
                                    val ci = continueItems.firstOrNull {
                                        it.book.id == book.id && it.book.source == book.source
                                    }
                                    if (ci != null) onResumeBook(ci) else onBookClick(book)
                                }
                            } else {
                                null
                            },
                            onSkip = if (onSkipItem != null) {
                                { onSkipItem(item) }
                            } else {
                                null
                            },
                            skipLabelRes = if (shelf.type == ShelfType.DISCOVERY_PROFILE) {
                                R.string.rec_not_interested
                            } else {
                                R.string.home_skip_series
                            },
                            onRemove = if (onRemoveItem != null) {
                                { onRemoveItem(item) }
                            } else {
                                null
                            },
                            feedback = feedback,
                            testTag = cardTag,
                        )
                    }
                }
                if (expandedNow) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        visible.forEach { card(it) }
                    }
                } else {
                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        state = rowState,
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(visible, key = {
                            val listing = it.externalListing
                            if (listing != null) "ext:${listing.provider}:${listing.storefront}:${listing.listingId}"
                            else "${it.seriesId.orEmpty()}:${it.book?.source}:${it.book?.id}"
                        }, itemContent = { card(it) })
                    }

                }
            }
        }
    }
}

/**
 * One mixed-mode external card (discovery design section 1 + the Popular
 * chart rows): a verified offer that cannot start in ReadAloud yet, rendered
 * with its real cover, published rating (when the provider exposes one —
 * never a fabricated score), narrator, the measure label that placed it, and
 * the provider label. Opens the shared book view.
 */
@Composable
private fun ExternalShelfCard(
    possibleCopy: Boolean,
    feedback: @Composable () -> Unit,
    listing: org.readaloud.app.domain.model.ExternalListing,
    measureLabelRes: Int?,
    showMissingRating: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clickable { onClick() }
            .width(150.dp),
    ) {
        BookCover(
            coverUrl = listing.coverUrl,
            modifier = Modifier
                .fillMaxWidth()
                .height(200.dp),
        )
        Text(
            text = listing.title,
            style = MaterialTheme.typography.bodyMedium,
            minLines = 2,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )
        if (!listing.author.isNullOrBlank()) {
            Text(
                text = listing.author,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (!listing.narrator.isNullOrBlank()) {
            Text(
                text = listing.narrator,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                val rating = listing.rating?.takeIf { it.isPublished() }
                if (rating != null) {
                    org.readaloud.app.ui.components.PublishedRating(rating, listing.narrator)
                } else if (showMissingRating) {
                    Text(stringResource(R.string.chart_no_published_rating),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            feedback()
        }
        Text(stringResource(if (possibleCopy) R.string.card_possible_copy else R.string.card_check),
            style = MaterialTheme.typography.labelSmall)
        SeriesLink(listing)
        measureLabelRes?.let { labelRes ->
            Text(
                text = stringResource(labelRes),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = listing.provider.displayName,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun ExploreGenresLane(
    genres: List<Pair<String, String>>,
    loading: Boolean,
    onGenreClick: (String) -> Unit,
) {
    Column(modifier = Modifier.padding(bottom = 8.dp)) {
        Text(
            text = stringResource(R.string.home_explore_genres),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .testTag(HomeTags.GENRE_LANE),
        )
        if (loading && genres.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(modifier = Modifier.size(24.dp))
            }
        }
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(genres) { (token, label) ->
                AssistChip(
                    onClick = { onGenreClick(token) },
                    label = { Text(label, maxLines = 1) },
                    // The tag carries the TOKEN: tests and dedupe address the
                    // routing value, the chip shows the label.
                    modifier = Modifier.testTag("${HomeTags.GENRE_CHIP}.$token"),
                )
            }
        }
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun ColdStartDiscovery(onBrowseClick: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .testTag(HomeTags.EMPTY),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(R.string.home_discover_prompt),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = stringResource(R.string.home_pick_book),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
            Button(
                onClick = onBrowseClick,
                modifier = Modifier
                    .padding(top = 12.dp)
                    .testTag(HomeTags.BROWSE_BUTTON),
            ) {
                Text(stringResource(R.string.home_browse_books))
            }
        }
    }
}

/** Localized lane title per shelf type (shared with the shelf preferences UI). */
internal fun ShelfType.titleRes(): Int = when (this) {
    ShelfType.CONTINUE_LISTENING -> R.string.home_continue_listening
    ShelfType.RECENTLY_AVAILABLE -> R.string.home_new_releases
    // Lanes that arrive with their phases keep a stable fallback title.
    ShelfType.CONTINUE_SERIES -> R.string.home_continue_series
    ShelfType.NEW_FROM_FAVOURITES -> R.string.home_new_releases
    ShelfType.RECOMMENDED -> R.string.home_recommended
    ShelfType.NEW_IN_FAVOURITE_GENRES -> R.string.home_new_releases
    ShelfType.EXPLORE_GENRES -> R.string.home_new_releases
    ShelfType.SAVED_SEARCH -> R.string.home_new_releases
    ShelfType.POPULAR -> R.string.home_popular
    ShelfType.DISCOVERY_PROFILE -> R.string.profiles_manage
    ShelfType.NATIVE_CHART -> R.string.discover_charts
}

@Composable
private fun FeedbackMenu(item: ShelfItem, state: HomeViewModel.HomeUiState, hidden: Boolean, choose: (CardAction) -> Unit) {
    val id = item.feedbackKey()
    var open by remember(id) { mutableStateOf(false) }
    val title = item.book?.title ?: item.externalListing?.title.orEmpty()
    Box {
        androidx.compose.material3.IconButton(onClick = { open = true }, modifier = Modifier.testTag("feedback.$id")) {
            androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Default.MoreVert,
                stringResource(R.string.feedback_actions, title))
        }
        androidx.compose.material3.DropdownMenu(open, { open = false }) {
            CardAction.entries.forEach { action ->
                val label = when (action) {
                    CardAction.MORE -> if (id in state.likes) R.string.feedback_remove_like else R.string.feedback_more
                    CardAction.LESS -> if (hidden) R.string.feedback_restore else R.string.feedback_less
                    CardAction.FINISHED -> if (id in state.markedRead) R.string.series_read_elsewhere_on else R.string.feedback_finished
                }
                androidx.compose.material3.DropdownMenuItem(
                    text = { Text(stringResource(label)) }, modifier = Modifier.testTag("feedback.${action.name}"),
                    onClick = { open = false; choose(action) },
                )
            }
        }
    }
}

@Composable
internal fun catalogueChartTitle(shelf: Shelf): String {
    val source = shelf.items.first().book!!.source
    val measure = requireNotNull(shelf.chartMeasure)
    val title = stringResource(org.readaloud.app.ui.screens.discovery.chartTitle(measure))
    if (measure == org.readaloud.app.domain.model.PopularRanking.Measure.FEED_POPULARITY) return title
    return "$title · " + stringResource(org.readaloud.app.ui.screens.search.sourceLabelRes(source))
}
