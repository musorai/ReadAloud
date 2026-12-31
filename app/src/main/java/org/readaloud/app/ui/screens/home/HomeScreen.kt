// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.home

import androidx.compose.ui.unit.sp

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import org.readaloud.app.R
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.ContinueItem
import org.readaloud.app.domain.model.ProfileKind
import org.readaloud.app.domain.model.Shelf
import org.readaloud.app.domain.model.ShelfItem
import org.readaloud.app.domain.model.ShelfState
import org.readaloud.app.domain.model.ShelfType
import org.readaloud.app.ui.components.BookCard
import org.readaloud.app.ui.components.CoverAction
import org.readaloud.app.ui.components.InterestSheetTags
import org.readaloud.app.ui.components.SeriesMenuItems
import org.readaloud.app.util.catching

object HomeTags {
    const val EMPTY = "home.empty"
    const val BROWSE_BUTTON = "home.browseButton"
    const val SHELF_SECTION = "home.shelfSection"
    const val TOP_RATED_GENRES = "home.topRatedGenres"
    const val SHELF_LOADING = "home.shelfLoading"
    const val SHELF_RETRY = "home.shelfRetry"
    const val CARD = "home.card"
    const val SNACKBAR = "home.snackbar"
    // Discovery personalization (discovery design section 1).
    const val INTEREST_INVITATION = "home.interestInvitation"
    val INTEREST_SHEET: String get() = InterestSheetTags.SHEET
    val INTEREST_CHIP: String get() = InterestSheetTags.CHIP
    val INTEREST_SAVE: String get() = InterestSheetTags.SAVE
    val INTEREST_SKIP: String get() = InterestSheetTags.SKIP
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
    onExternalListingClick: (org.readaloud.app.domain.model.ExternalListing) -> Unit = {},
    onChartListing: (ShelfItem) -> Unit = {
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
                contentPadding = PaddingValues(bottom = 8.dp),
            ) {
                // Keep the top anchored when history arrives after the first recommendations.
                // Away from the top, lazy list keys preserve the reader's current shelf.
                item(key = "home.top") { Spacer(Modifier.height(8.dp)) }
                if (state.shelves.isEmpty()) {
                    item(key = "coldstart") {
                        ColdStartDiscovery(onBrowseClick = onBrowseClick)
                    }
                } else {
                    items(state.shelves, key = { it.key }) { shelf ->
                        ShelfLane(
                            shelf = shelf,
                            cardActions = { item, tag, skip, skipLabel ->
                                FeedbackMenu(item, state, tag, skip, skipLabel) { action ->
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
                            onChartListing = onChartListing,
                            onProfilePicks = onProfilePicks,
                            onEditInterests = { viewModel.openInterestSheet() },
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
                item(key = "manage_profiles") {
                    HomeShortcuts(
                        hasPins = state.profiles.pinnedIds.isNotEmpty(),
                        interestsSet = state.interestSetupDone,
                        onProfiles = onProfiles,
                        onInterests = viewModel::openInterestSheet,
                        onListenAgain = onListenAgain,
                    )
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

@Composable
private fun HomeShortcuts(
    hasPins: Boolean,
    interestsSet: Boolean,
    onProfiles: () -> Unit,
    onInterests: () -> Unit,
    onListenAgain: () -> Unit,
) {
    Surface(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column {
            Shortcut(Icons.Default.Tune, R.string.profiles_manage, "home.profiles", onProfiles,
                if (hasPins) null else R.string.home_pin_profiles_hint)
            HorizontalDivider(Modifier.padding(start = 54.dp), color = MaterialTheme.colorScheme.outlineVariant)
            Shortcut(Icons.Default.FavoriteBorder,
                if (interestsSet) R.string.settings_discovery_edit_interests else R.string.interests_open,
                if (interestsSet) "home.interests" else HomeTags.INTEREST_INVITATION, onInterests)
            HorizontalDivider(Modifier.padding(start = 54.dp), color = MaterialTheme.colorScheme.outlineVariant)
            Shortcut(Icons.Default.History, R.string.my_books_listen_again, "home.listenAgain", onListenAgain)
        }
    }
}

@Composable
private fun Shortcut(icon: ImageVector, label: Int, tag: String, onClick: () -> Unit, hint: Int? = null) {
    Row(
        Modifier.fillMaxWidth().testTag(tag).clickable(onClick = onClick).padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f)) {
            Text(stringResource(label), style = MaterialTheme.typography.titleSmall)
            if (hint != null) Text(stringResource(hint), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ShelfLane(
    shelf: Shelf,
    cardActions: @Composable (ShelfItem, String, (() -> Unit)?, Int) -> Unit,
    continueItems: List<ContinueItem>,
    onBookClick: (Book) -> Unit,
    onResumeBook: (ContinueItem) -> Unit,
    onRetry: () -> Unit,
    onSkipItem: ((ShelfItem) -> Unit)? = null,
    onRemoveItem: ((ShelfItem) -> Unit)? = null,
    onSeeAll: (String) -> Unit = {},
    onProfilePicks: (String) -> Unit,
    onEditInterests: () -> Unit = {},
    onChartListing: (ShelfItem) -> Unit,
    onListingClick: (org.readaloud.app.domain.model.ExternalListing) -> Unit = {},
    onSeriesGap: (String, String, Int) -> Unit,
) {
    var expanded by rememberSaveable(shelf.key) { mutableStateOf(false) }
    // Each source finishes independently. A keyed LazyRow would otherwise keep
    // the first arriving card in view even after higher-rated titles precede it.
    val ranked = shelf.profile?.kind == ProfileKind.TOP_RATED || shelf.profile?.kind == ProfileKind.BESTSELLERS
    val firstRating = if (ranked) shelf.items.firstOrNull()?.feedbackKey() else null
    val rowState = androidx.compose.runtime.key(firstRating) { rememberLazyListState() }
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
            if (shelf.profile?.kind == ProfileKind.TOP_RATED) {
                androidx.compose.material3.Surface(
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                    border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .padding(end = 6.dp)
                        .clickable(onClick = onEditInterests)
                        .testTag(HomeTags.TOP_RATED_GENRES),
                ) {
                    Text(
                        text = stringResource(R.string.discover_v2_top_rated_genres),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            }
            // "See all" opens the lane's full list (paginated feeds only).
            if (shelf.seeAll || canExpand) {
                TextButton(
                    onClick = {
                        when {
                            canExpand -> expanded = !expanded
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
                Text(
                    stringResource(R.string.home_no_matches), Modifier.padding(horizontal = 16.dp),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            ShelfState.SUCCESS -> {
                val visible = if (shelf.type == ShelfType.POPULAR) shelf.items.take(10) else shelf.items
                val card: @Composable (ShelfItem) -> Unit = { item ->
                    val book = item.book
                    val external = item.externalListing
                    val identity = if (external != null) "EXT.${external.provider.name}.${external.listingId}"
                        else "${requireNotNull(book).source.name}.${book.id}"
                    val tag = "${HomeTags.CARD}.${shelf.type.name}$tagSuffix.$identity"
                    val skip = if (book != null && onSkipItem != null) ({ onSkipItem(item) }) else null
                    val saved = if (item.isResume && book != null) continueItems.firstOrNull {
                        it.book.id == book.id && it.book.source == book.source
                    } else null
                    BookCard(
                        remainingMs = saved?.remainingMs,
                        item = item,
                        testTag = tag,
                        onClick = {
                            when {
                                external != null && item.chartMeasure != null -> onChartListing(item)
                                external != null -> onListingClick(external)
                                item.missingSeriesVolume != null && item.seriesId != null && item.seriesLabel != null ->
                                    onSeriesGap(item.seriesId, item.seriesLabel, item.missingSeriesVolume)
                                else -> onBookClick(requireNotNull(book))
                            }
                        },
                        onResume = saved?.let { { onResumeBook(it) } },
                        onRemove = onRemoveItem?.let { remove -> { remove(item) } },
                        actions = {
                            cardActions(item, tag, skip, if (shelf.type == ShelfType.DISCOVERY_PROFILE)
                                R.string.rec_not_interested else R.string.home_skip_series)
                        },
                    )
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
    ShelfType.EXPLORE_GENRES -> R.string.home_explore_genres
    ShelfType.SAVED_SEARCH -> R.string.saved_searches_title
    ShelfType.POPULAR -> R.string.home_popular
    ShelfType.DISCOVERY_PROFILE -> R.string.profiles_manage
}

@Composable
private fun FeedbackMenu(
    item: ShelfItem,
    state: HomeViewModel.HomeUiState,
    tag: String,
    skip: (() -> Unit)?,
    skipLabel: Int,
    choose: (CardAction) -> Unit,
) {
    val id = item.feedbackKey()
    val hidden = id in state.hiddenFeedback
    var open by remember(id) { mutableStateOf(false) }
    val title = item.book?.title ?: item.externalListing?.title.orEmpty()
    Box {
        CoverAction(Icons.Default.MoreVert, stringResource(R.string.feedback_actions, title),
            "feedback.$id") { open = true }
        androidx.compose.material3.DropdownMenu(open, { open = false }) {
            if (item.missingSeriesVolume == null) {
                SeriesMenuItems(item) { open = false }
            }
            if (skip != null) {
                androidx.compose.material3.DropdownMenuItem(
                    text = { Text(stringResource(skipLabel)) }, modifier = Modifier.testTag("$tag.skip"),
                    onClick = { open = false; skip() },
                )
            }
            if (item.missingSeriesVolume == null) CardAction.entries.forEach { action ->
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
