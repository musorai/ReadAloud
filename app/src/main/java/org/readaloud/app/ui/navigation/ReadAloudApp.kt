// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.navigation

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import org.readaloud.app.R
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.RecordingConstraints
import org.readaloud.app.domain.model.ListeningCategory
import org.readaloud.app.ui.screens.detail.BookDetailScreen
import org.readaloud.app.ui.screens.entity.EntityScreen
import org.readaloud.app.ui.screens.following.FollowingScreen
import org.readaloud.app.ui.screens.home.HomeScreen
import org.readaloud.app.ui.screens.library.LibraryScreen
import org.readaloud.app.ui.screens.miniplayer.MiniPlayer
import org.readaloud.app.ui.screens.miniplayer.MiniPlayerViewModel
import org.readaloud.app.ui.screens.player.PlayerScreen
import org.readaloud.app.ui.screens.savedsearches.SavedSearchesScreen
import org.readaloud.app.ui.screens.search.SearchScreen
import org.readaloud.app.ui.screens.shelflist.ShelfListScreen
import org.readaloud.app.ui.screens.home.titleRes
import org.readaloud.app.ui.screens.search.SearchTopBar
import org.readaloud.app.ui.screens.search.SearchViewModel
import org.readaloud.app.ui.screens.series.SeriesDetailScreen
import org.readaloud.app.ui.screens.work.WorkScreen
import org.readaloud.app.ui.screens.settings.SettingsScreen
import org.readaloud.app.ui.screens.trash.TrashScreen
import org.readaloud.app.ui.screens.updates.UpdatesScreen
import org.readaloud.app.util.catching

/**
 * App shell (Phase 8 redesign).
 *
 * Bottom bar: Home / Search / Library. Download management lives inside
 * Library's Downloaded tab. The bar (and the mini-player above it) hide on
 * the player and settings routes.
 *
 * Tab semantics (replaces the broken saveState/restoreState pattern):
 * - tapping a tab that is on the back stack pops everything above it
 *   (its state survives);
 * - tapping a tab that is not on the stack pops back to the last visited tab
 *   (dropping pushed detail/player/settings) and pushes the new tab.
 * No launchSingleTop, no saveState/restoreState - those flags caused dead
 * taps and stale-screen resurrection in Navigation Compose 2.10.
 *
 * F7.10 (M41): the whole-back-stack read moved off the restricted
 * `NavController.currentBackStack` (suppressed since F0.2) onto public API:
 * tab presence uses `getBackStackEntry` (throws when absent), and the last
 * visited tab comes from a saved tab history mirrored through
 * `OnDestinationChangedListener`. Tab behaviour is unchanged.
 */
@Composable
fun ReadAloudApp(
    searchViewModel: SearchViewModel,
    miniPlayerViewModel: MiniPlayerViewModel,
    sharedImport: android.net.Uri? = null,
    onSharedImportOpened: () -> Unit = {},
    onSharedImportCancelled: () -> Unit = {},
) {
    val navController = rememberNavController()
    val context = LocalContext.current
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val isSharedImport = currentRoute == Screen.ImportBooks.route &&
        backStackEntry?.arguments?.getString("sharedImport") != null

    androidx.compose.runtime.LaunchedEffect(sharedImport, currentRoute) {
        if (sharedImport != null && currentRoute != null) {
            if (isSharedImport) navController.popBackStack()
            navController.navigate(Screen.ImportBooks.createRoute(sharedImport))
            onSharedImportOpened()
        }
    }

    // The last visited tabs, most recent last (public API mirror; see the
    // class KDoc). Tapping a tab that is not on the stack pops to this.
    val tabHistory = rememberSaveable {
        mutableStateListOf(Screen.Home.route)
    }
    DisposableEffect(navController) {
        val listener = NavController.OnDestinationChangedListener { _, destination, _ ->
            val route = destination.route.orEmpty()
            if (route in Screen.TAB_ROUTES) {
                // Trim everything after this tab's last occurrence: a push
                // appends, a pop truncates - mirroring the real stack's tabs.
                val index = tabHistory.lastIndexOf(route)
                if (index >= 0) {
                    while (tabHistory.size > index + 1) {
                        tabHistory.removeAt(tabHistory.lastIndex)
                    }
                }
                if (tabHistory.lastOrNull() != route) tabHistory.add(route)
            }
        }
        navController.addOnDestinationChangedListener(listener)
        onDispose { navController.removeOnDestinationChangedListener(listener) }
    }

    val isPlayer = currentRoute == Screen.Player.route
    val isSeriesSearch = currentRoute == Screen.SeriesSearch.route
    val isCharts = currentRoute == Screen.Charts.route
    val isSourceCharts = currentRoute == Screen.SourceCharts.route
    val isDiscoverCollection = currentRoute == Screen.DiscoverCollection.route
    val isProfileScreen = currentRoute in listOf(Screen.Profiles.route, Screen.ProfileEdit.route, Screen.Picks.route)
    val seriesSearchViewModel: SearchViewModel? = if (isSeriesSearch) {
        backStackEntry?.let { androidx.hilt.navigation.compose.hiltViewModel(it) }
    } else null
    val activeSearchViewModel = seriesSearchViewModel ?: searchViewModel
    val isMyBooks = currentRoute == Screen.ListenAgain.route || currentRoute == Screen.MyBooks.route || currentRoute == Screen.LibraryHolding.route
    val isImportBooks = currentRoute == Screen.ImportBooks.route
    fun cancelImport() {
        navController.popBackStack()
        if (isSharedImport) onSharedImportCancelled()
    }
    androidx.activity.compose.BackHandler(enabled = isSharedImport, onBack = ::cancelImport)
    val isSettings = currentRoute == Screen.Settings.route || currentRoute == Screen.Backup.route ||
        currentRoute == Screen.Licenses.route
    val isSourcePriority = currentRoute == Screen.SourcePriority.route
    val isDiscoverySources = currentRoute == Screen.DiscoverySources.route
    val isDetail = currentRoute == Screen.BookDetail.route
    val isDiscoveryBook = currentRoute == Screen.DiscoveryBook.route
    val isFollowing = currentRoute == Screen.Following.route
    val isSavedSearches = currentRoute == Screen.SavedSearches.route
    val isUpdates = currentRoute == Screen.Updates.route
    val isTrash = currentRoute == Screen.Trash.route
    // The trash is a pushed management screen (like Following/SavedSearches/
    // Updates): excluded from the bottom bar. Discovery sources (D02) is a
    // pushed Settings destination with the same treatment.
    val showBottomBar = !isPlayer && !isSettings && !isSourcePriority && !isDiscoverySources && !isFollowing &&
        !isSavedSearches && !isUpdates && !isTrash && !isMyBooks && !isImportBooks && !isSeriesSearch && !isCharts &&
        !isSourceCharts && !isDiscoverCollection && !isProfileScreen

    val miniPlayerState by miniPlayerViewModel.state.collectAsStateWithLifecycle()
    // Phase 11: the mini-player is the persistent Home control surface (the hero
    // card is gone), so it shows on Home too, not just other tabs.
    val showMiniPlayer = showBottomBar && miniPlayerState.hasBook

    fun openBook(bookId: String, source: String, constraints: RecordingConstraints = RecordingConstraints()) {
        navController.navigate(Screen.BookDetail.createRoute(bookId, source, constraints))
    }

    fun onTabSelected(tabRoute: String) {
        if (tabRoute == Screen.Search.route && currentRoute == Screen.Search.route) {
            searchViewModel.backToLanding()
            return
        }
        // Tab presence on the REAL back stack, via public API: getBackStackEntry
        // throws IllegalArgumentException when the route is absent.
        val onStack = catching { navController.getBackStackEntry(tabRoute) }.isSuccess
        if (onStack) {
            // Tab is on the stack: pop everything above it (state survives)
            navController.popBackStack(tabRoute, inclusive = false)
        } else {
            // Pop pushed flows above the last visited tab, then push the new
            // tab. The history can name a route that is not on the restored
            // stack (process death): walk it from the end and pop to the
            // newest tab entry the stack actually accepts (F7.10 review).
            val popTarget = tabHistory.lastOrNull { historyRoute ->
                catching { navController.getBackStackEntry(historyRoute) }.isSuccess
            } ?: Screen.Home.route
            navController.navigate(tabRoute) {
                popUpTo(popTarget) { inclusive = false }
            }
        }
    }

    val searchContent: @Composable (SearchViewModel) -> Unit = { model ->
        SearchScreen(
            viewModel = model,
            onSaveProfile = if (isSeriesSearch) null else { filters, title ->
                navController.navigate(Screen.ProfileEdit.fromCatalogue(filters, title))
            },
            isSeriesLookup = isSeriesSearch,
            onOpenSourceChartsPage = { source, measure ->
                navController.navigate(Screen.SourceCharts.createRoute(source.key, measure.name))
            },
            onShelfExternalItem = { item ->
                val listing = item.listing
                navController.navigate(
                    Screen.DiscoveryBook.createRoute(
                        "ext:${listing.provider.name}:${listing.storefront}:${listing.listingId}",
                        chartMeasure = item.detailMeasure,
                        chartRank = item.detailRank,
                    ),
                )
            },
            onShelfConnectedBook = { book ->
                if (book.offlineMetadata) {
                    navController.navigate(
                        Screen.DiscoveryBook.createRoute(
                            "rec:${book.source.name}:${book.id}",
                            indexOrigin = true,
                        ),
                    )
                } else {
                    openBook(book.id, book.source.name)
                }
            },
            onBookClick = { book, constraints ->
                if (book.offlineMetadata) navController.navigate(Screen.DiscoveryBook.createRoute(
                    "rec:${book.source.name}:${book.id}", constraints, indexOrigin = true,
                )) else openBook(book.id, book.source.name, constraints)
            },
            onExternalListingClick = { listing ->
                navController.navigate(
                    Screen.DiscoveryBook.createRoute(
                        "ext:${listing.provider.name}:${listing.storefront}:${listing.listingId}",
                    ),
                )
            },
            onWorkClick = { work ->
                navController.navigate(
                    Screen.Work.createRoute(
                        work.workKey,
                        work.title,
                        work.author,
                        work.firstPublishYear,
                        work.provider,
                    ),
                )
            },
            onManageSources = {
                // D02: the manage-sources CTA opens the Discovery
                // sources destination directly (the provider controls'
                // real home); back returns to Discover.
                navController.navigate(Screen.DiscoverySources.route)
            },
            onEntityClick = { ref ->
                navController.navigate(
                    Screen.Entity.createRoute(ref.kind.name, ref.source.name, ref.id, ref.name),
                )
            },
            onOpenLibrary = { onTabSelected(Screen.Library.route) },
            onOpenCollection = { id, market ->
                navController.navigate(Screen.DiscoverCollection.createRoute(id, market))
            },
            onOpenUpdates = { navController.navigate(Screen.Updates.route) },
            onOpenFollowing = { navController.navigate(Screen.Following.route) },
            onOpenBookById = { bookId, sourceName -> openBook(bookId, sourceName) },
        )
    }

    Scaffold(
        topBar = {
            when {
                isPlayer -> Unit
                currentRoute == Screen.Search.route || isSeriesSearch -> {
                    val searchState by activeSearchViewModel.uiState.collectAsStateWithLifecycle()
                    if (isSeriesSearch || searchState.privateOrigin) {
                        SearchTopBar(
                            state = searchState,
                            onQueryChanged = activeSearchViewModel::onQueryChanged,
                            onSearchOpened = activeSearchViewModel::onSearchOpened,
                            onSearchClosed = {
                                if (isSeriesSearch) navController.popBackStack() else activeSearchViewModel.closeSearch()
                            },
                            onConsumeSearchFocus = activeSearchViewModel::consumeSearchFocus,
                            onOpenSettings = {
                                navController.navigate(Screen.Settings.route) {
                                    popUpTo(Screen.Settings.route) { inclusive = false }
                                }
                            },
                            onSaveSearch = activeSearchViewModel::saveCurrentSearch,
                            onSearchSubmitted = activeSearchViewModel::onSearchSubmitted,
                        )
                    } else {
                        org.readaloud.app.ui.screens.search.DiscoverPageTopBar(
                            state = searchState,
                            onQueryChanged = activeSearchViewModel::onQueryChanged,
                            onSearchSubmitted = activeSearchViewModel::onSearchSubmitted,
                            onSaveSearch = activeSearchViewModel::saveCurrentSearch,
                            onBackToLanding = activeSearchViewModel::backToLanding,
                            onOpenSettings = {
                                navController.navigate(Screen.Settings.route) {
                                    popUpTo(Screen.Settings.route) { inclusive = false }
                                }
                            },
                        )
                    }
                }
                isSourceCharts -> org.readaloud.app.ui.screens.discovery.SourceChartsTopBar(
                    onBack = { navController.popBackStack() },
                    onOpenClassicCharts = { navController.navigate(Screen.Charts.overview) },
                )
                else -> TopAppBar(
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Image(
                                painter = painterResource(R.drawable.readaloud_brand_mark),
                                contentDescription = null,
                                modifier = Modifier.size(28.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                when (currentRoute) {
                                    Screen.Search.route -> stringResource(R.string.nav_discover)
                                    Screen.ShelfList.route -> {
                                        val shelf = org.readaloud.app.domain.model.ShelfType.entries.firstOrNull {
                                            it.name == backStackEntry?.arguments?.getString("shelfType")?.substringBefore(':')
                                        }
                                        if (shelf == null) stringResource(R.string.nav_home)
                                        else stringResource(shelf.titleRes())
                                    }
                                    Screen.ListingSeries.route, Screen.SeriesDetail.route ->
                                        stringResource(R.string.following_type_series)
                                    Screen.Charts.route -> stringResource(R.string.discover_charts)
                                    Screen.SourceCharts.route -> stringResource(R.string.discover_top_by_source)
                                    Screen.DiscoverCollection.route -> stringResource(R.string.discover_v2_series_starters_title)
                                    Screen.Profiles.route -> stringResource(R.string.profiles_manage)
                                    Screen.ProfileEdit.route -> stringResource(R.string.profiles_edit)
                                    Screen.Picks.route -> stringResource(R.string.discover_picks)
                                    Screen.Library.route -> stringResource(R.string.nav_library)
                                    Screen.ListenAgain.route -> stringResource(R.string.my_books_listen_again)
                                    Screen.MyBooks.route, Screen.LibraryHolding.route -> stringResource(R.string.library_my_books)
                                    Screen.ImportBooks.route -> stringResource(R.string.library_import_books)
                                    Screen.Settings.route -> stringResource(R.string.nav_settings)
                                    Screen.Backup.route -> stringResource(R.string.backup_title)
                                    Screen.Licenses.route -> stringResource(R.string.ui_licenses)
                                    Screen.DiscoverySources.route ->
                                        stringResource(R.string.settings_discovery_sources)
                                    Screen.DiscoveryBook.route ->
                                        stringResource(R.string.detail_where_to_listen)
                                    Screen.SourcePriority.route -> stringResource(R.string.source_priority_title)
                                    Screen.Following.route -> stringResource(R.string.following_title)
                                    Screen.SavedSearches.route -> stringResource(R.string.saved_searches_title)
                                    Screen.Updates.route -> stringResource(R.string.updates_title)
                                    Screen.Trash.route -> stringResource(R.string.trash_title)
                                    else -> stringResource(R.string.app_name)
                                }
                            )
                        }
                    },
                    navigationIcon = {
                        if (isDetail || isDiscoveryBook || isSettings || isSourcePriority || isDiscoverySources || isFollowing ||
                            isSavedSearches || isUpdates || isMyBooks || isImportBooks || isCharts || isSourceCharts ||
                            isDiscoverCollection || isProfileScreen || isTrash ||
                            currentRoute == Screen.Entity.route || currentRoute == Screen.SeriesDetail.route ||
                            currentRoute == Screen.ListingSeries.route ||
                            currentRoute == Screen.ShelfList.route
                        ) {
                            IconButton(
                                onClick = { if (isImportBooks) cancelImport() else navController.popBackStack() },
                                modifier = Modifier.testTag("nav.back"),
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = stringResource(R.string.nav_back),
                                )
                            }
                        }
                    },
                    actions = {
                        if (currentRoute in Screen.TAB_ROUTES) {
                            IconButton(
                                onClick = {
                                    navController.navigate(Screen.Settings.route) {
                                        popUpTo(Screen.Settings.route) { inclusive = false }
                                    }
                                },
                                modifier = Modifier.testTag("nav.settings"),
                            ) {
                                Icon(
                                    Icons.Filled.Settings,
                                    contentDescription = stringResource(R.string.nav_settings),
                                )
                            }
                        }
                    },
                )
            }
        },
        bottomBar = {
            if (showBottomBar) {
                Column {
                    if (showMiniPlayer) {
                        MiniPlayer(
                            state = miniPlayerState,
                            onPlayPause = miniPlayerViewModel::onPlayPause,
                            onRetry = miniPlayerViewModel::onRetry,
                            onClick = {
                                val bookId = miniPlayerState.bookId
                                val source = miniPlayerState.source
                                if (bookId != null && source != null) {
                                    navController.navigate(
                                        Screen.Player.createRoute(bookId, source.name)
                                    )
                                }
                            },
                        )
                    }
                    NavigationBar {
                        val tabMeta = mapOf(
                            Screen.Home to (Icons.Filled.Home to R.string.nav_home),
                            Screen.Search to (Icons.Filled.Explore to R.string.nav_discover),
                            Screen.Library to (Icons.Outlined.MenuBook to R.string.nav_library),
                        )
                        Screen.TABS.forEach { screen ->
                            val (icon, labelRes) = tabMeta[screen]
                                ?: (Icons.Filled.Home to R.string.nav_home)
                            val label = stringResource(labelRes)
                            NavigationBarItem(
                                selected = currentRoute == screen.route,
                                onClick = { onTabSelected(screen.route) },
                                icon = { Icon(icon, contentDescription = label) },
                                label = { Text(label) },
                                modifier = Modifier.testTag("nav.${screen.route}"),
                            )
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        androidx.compose.runtime.CompositionLocalProvider(
            org.readaloud.app.ui.components.LocalSeriesRoute provides { route -> navController.navigate(route) },
        ) {
        NavHost(
            navController = navController,
            startDestination = Screen.Home.route,
            modifier = Modifier.padding(innerPadding),
        ) {
            composable(Screen.Home.route) {
                HomeScreen(
                    onBookClick = { book -> openBook(book.id, book.source.name) },
                    onExternalListingClick = { listing ->
                        // Mixed-mode For-you cards open the shared book view
                        // (discovery design section 1).
                        navController.navigate(
                            Screen.DiscoveryBook.createRoute(
                                "ext:${listing.provider.name}:${listing.storefront}:${listing.listingId}",
                            ),
                        )
                    },
                    onChartListing = { item ->
                        item.externalListing?.let { listing ->
                            navController.navigate(Screen.DiscoveryBook.createRoute(
                                "ext:${listing.provider.name}:${listing.storefront}:${listing.listingId}",
                                chartMeasure = item.chartMeasure?.name,
                                chartRank = item.providerRank,
                            ))
                        }
                    },
                    onResumeBook = { item ->
                        // F2.4: the Player route carries the request; the
                        // PlayerViewModel sends PLAY_BOOK through its own
                        // controller after it connects.
                        navController.navigate(
                            Screen.Player.createRoute(
                                item.book.id,
                                item.book.source.name,
                                item.position.chapterId,
                                item.position.positionMs,
                                play = true,
                            )
                        )
                    },
                    onOpenPlayer = { bookId, source ->
                        navController.navigate(Screen.Player.createRoute(bookId, source))
                    },
                    onBrowseClick = { onTabSelected(Screen.Search.route) },
                    onProfiles = { navController.navigate(Screen.Profiles.route) },
                    onListenAgain = { navController.navigate(Screen.ListenAgain.route) },
                    onProfilePicks = { navController.navigate(Screen.Picks.createRoute(it)) },
                    onSeriesGap = { seriesId, name, volume ->
                        val source = seriesId.substringAfter(':', "").substringBefore(':')
                        if (BookSource.entries.any { it.name == source }) {
                            navController.navigate(Screen.SeriesSearch.createRoute(source, "$name $volume"))
                        }
                    },
                    onSeeAll = { shelfType ->
                        navController.navigate(Screen.ShelfList.createRoute(shelfType))
                    },
                    onGenreClick = { genre ->
                        // F7.10: a Home genre tap SELECTS the genre (never
                        // toggles) and opens the field through the one entry
                        // point that resets the transient session (scope,
                        // language, sort, focus).
                        searchViewModel.openWith(genre = genre)
                        onTabSelected(Screen.Search.route)
                    },
                )
            }
            composable(Screen.Search.route) {
                searchContent(searchViewModel)
            }
            composable(Screen.Profiles.route) {
                org.readaloud.app.ui.screens.discovery.DiscoveryProfilesScreen(
                    onEdit = { navController.navigate(Screen.ProfileEdit.createRoute(profileId = it)) },
                    onNew = { navController.navigate(Screen.ProfileEdit.createRoute(duplicateId = it)) },
                    onOpenPicks = { navController.navigate(Screen.Picks.createRoute()) },
                )
            }
            composable(
                Screen.ProfileEdit.route,
                arguments = listOf(
                    navArgument("profileId") { type = NavType.StringType; nullable = true; defaultValue = null },
                    navArgument("duplicateId") { type = NavType.StringType; nullable = true; defaultValue = null },
                    navArgument("profileFilters") { type = NavType.StringType; nullable = true; defaultValue = null },
                    navArgument("profileText") { type = NavType.StringType; nullable = true; defaultValue = null },
                    navArgument("profileMaxMinutes") { type = NavType.StringType; nullable = true; defaultValue = null },
                    navArgument("profileSortByTitle") { type = NavType.StringType; nullable = true; defaultValue = null },
                ),
            ) { entry ->
                org.readaloud.app.ui.screens.discovery.DiscoveryProfileEditor(
                    profileId = entry.arguments?.getString("profileId"),
                    duplicateId = entry.arguments?.getString("duplicateId"),
                    seedFilters = RecordingConstraints.decode(entry.arguments?.getString("profileFilters")),
                    seedText = entry.arguments?.getString("profileText").orEmpty(),
                    seedMaxMinutes = entry.arguments?.getString("profileMaxMinutes")?.toIntOrNull(),
                    seedSortByTitle = entry.arguments?.getString("profileSortByTitle")?.toBooleanStrictOrNull(),
                    onDone = { navController.popBackStack() },
                )
            }
            composable(
                Screen.Picks.route,
                arguments = listOf(navArgument("profileId") { type = NavType.StringType; nullable = true; defaultValue = null }),
            ) { entry ->
                val home: org.readaloud.app.ui.screens.home.HomeViewModel = androidx.hilt.navigation.compose.hiltViewModel(
                    remember(entry) { navController.getBackStackEntry(Screen.Home.route) },
                )
                org.readaloud.app.ui.screens.discovery.DiscoveryPicksScreen(
                    profileId = entry.arguments?.getString("profileId"),
                    home = home,
                    onProfiles = { navController.navigate(Screen.Profiles.route) },
                    onEdit = { navController.navigate(Screen.ProfileEdit.createRoute(profileId = it)) },
                    onSaveFilters = { profile, query, maxMinutes, sortByTitle ->
                        navController.navigate(Screen.ProfileEdit.fromPicks(profile, query, maxMinutes, sortByTitle))
                    },
                    onBook = { book, check ->
                        if (check) navController.navigate(Screen.DiscoveryBook.createRoute("rec:${book.source.name}:${book.id}"))
                        else openBook(book.id, book.source.name)
                    },
                    onListing = { item ->
                        item.externalListing?.let { listing ->
                            navController.navigate(Screen.DiscoveryBook.createRoute(
                                "ext:${listing.provider.name}:${listing.storefront}:${listing.listingId}",
                                chartMeasure = item.chartMeasure?.name,
                                chartRank = item.providerRank,
                            ))
                        }
                    },
                )
            }
            composable(
                Screen.SourceCharts.route,
                arguments = listOf(
                    navArgument("source") { type = NavType.StringType; nullable = true; defaultValue = null },
                    navArgument("measure") { type = NavType.StringType; nullable = true; defaultValue = null },
                ),
            ) { entry ->
                org.readaloud.app.ui.screens.discovery.SourceChartsScreen(
                    initialSourceKey = entry.arguments?.getString("source"),
                    initialMeasureName = entry.arguments?.getString("measure"),
                    onExternalItem = { item ->
                        val listing = item.listing
                        navController.navigate(
                            Screen.DiscoveryBook.createRoute(
                                "ext:${listing.provider.name}:${listing.storefront}:${listing.listingId}",
                                chartMeasure = item.detailMeasure,
                                chartRank = item.detailRank,
                            ),
                        )
                    },
                    onConnectedBook = { book ->
                        if (book.offlineMetadata) {
                            navController.navigate(
                                Screen.DiscoveryBook.createRoute(
                                    "rec:${book.source.name}:${book.id}",
                                    indexOrigin = true,
                                ),
                            )
                        } else {
                            openBook(book.id, book.source.name)
                        }
                    },
                )
            }
            composable(
                Screen.DiscoverCollection.route,
                arguments = listOf(
                    navArgument("collectionId") { type = NavType.StringType },
                    navArgument("market") { type = NavType.StringType; nullable = true; defaultValue = null },
                ),
            ) { entry ->
                org.readaloud.app.ui.screens.discovery.DiscoverCollectionScreen(
                    collectionId = entry.arguments?.getString("collectionId").orEmpty(),
                    market = entry.arguments?.getString("market"),
                    onExternalItem = { item ->
                        val listing = item.listing
                        navController.navigate(
                            Screen.DiscoveryBook.createRoute(
                                "ext:${listing.provider.name}:${listing.storefront}:${listing.listingId}",
                                chartMeasure = item.detailMeasure,
                                chartRank = item.detailRank,
                            ),
                        )
                    },
                    onConnectedBook = { book ->
                        if (book.offlineMetadata) {
                            navController.navigate(
                                Screen.DiscoveryBook.createRoute(
                                    "rec:${book.source.name}:${book.id}",
                                    indexOrigin = true,
                                ),
                            )
                        } else {
                            openBook(book.id, book.source.name)
                        }
                    },
                )
            }
            composable(Screen.Charts.route, arguments = listOf(
                navArgument("market") { type = NavType.StringType; nullable = true; defaultValue = null },
                navArgument("measure") { type = NavType.StringType; nullable = true; defaultValue = null },
            )) {
                org.readaloud.app.ui.screens.discovery.DiscoveryChartsScreen(
                    onManageSources = { navController.navigate(Screen.DiscoverySources.route) },
                    onListing = { row ->
                        val listing = row.listing
                        navController.navigate(Screen.DiscoveryBook.createRoute(
                            "ext:${listing.provider.name}:${listing.storefront}:${listing.listingId}",
                            chartMeasure = row.measure.name,
                            chartRank = row.feedPosition + 1,
                        ))
                    },
                )
            }
            composable(
                route = Screen.SeriesSearch.route,
                arguments = listOf(
                    navArgument("source") { type = NavType.StringType },
                    navArgument("lookup") { type = NavType.StringType },
                ),
            ) { entry ->
                val model: SearchViewModel = androidx.hilt.navigation.compose.hiltViewModel(entry)
                androidx.compose.runtime.LaunchedEffect(model) {
                    val source = BookSource.entries.firstOrNull { it.name == entry.arguments?.getString("source") }
                        ?: return@LaunchedEffect
                    model.openSeriesLookup(entry.arguments?.getString("lookup").orEmpty(), source)
                }
                searchContent(model)
            }
            composable(Screen.Library.route) {
                LibraryScreen(
                    onImportBooks = { navController.navigate(Screen.ImportBooks.createRoute()) },
                    onMyBooks = { navController.navigate(Screen.MyBooks.route) },
                    onBookClick = { book -> openBook(book.id, book.source.name) },
                    onFollowingClick = { navController.navigate(Screen.Following.route) },
                    onSavedSearchesClick = { navController.navigate(Screen.SavedSearches.route) },
                    onUpdatesClick = { navController.navigate(Screen.Updates.route) },
                    onTrashClick = { navController.navigate(Screen.Trash.route) },
                )
            }
            composable(Screen.ListenAgain.route) {
                org.readaloud.app.ui.screens.mybooks.ListenAgainScreen(
                    onRecording = { book ->
                        navController.navigate(Screen.BookDetail.createRoute(book.id, book.source.name, checkAccess = true))
                    },
                )
            }
            composable(Screen.MyBooks.route) {
                org.readaloud.app.ui.screens.mybooks.MyBooksScreen(
                    onListenAgain = { navController.navigate(Screen.ListenAgain.route) },
                    onImport = { navController.navigate(Screen.ImportBooks.createRoute()) },
                    onBook = { navController.navigate(Screen.LibraryHolding.createRoute(it)) },
                    onManageSources = { navController.navigate(Screen.DiscoverySources.route) },
                    onBackup = { navController.navigate(Screen.Backup.route) },
                )
            }
            composable(
                route = Screen.LibraryHolding.route,
                arguments = listOf(navArgument("holdingId") { type = NavType.StringType }),
            ) { entry ->
                org.readaloud.app.ui.screens.mybooks.LibraryHoldingScreen(
                    holdingId = entry.arguments?.getString("holdingId").orEmpty(),
                    onRecording = { option ->
                        navController.navigate(Screen.BookDetail.createRoute(option.id, option.source.name, checkAccess = true))
                    },
                )
            }
            composable(
                route = Screen.ImportBooks.route,
                arguments = listOf(navArgument("sharedImport") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                }),
            ) {
                org.readaloud.app.ui.screens.mybooks.ImportBooksScreen(
                    onComplete = {
                        navController.popBackStack()
                        if (navController.currentDestination?.route != Screen.MyBooks.route) {
                            navController.navigate(Screen.MyBooks.route)
                        }
                    },
                    onCancel = ::cancelImport,
                )
            }
            composable(Screen.Settings.route) {
                SettingsScreen(
                    onOpenDiscoverySources = {
                        navController.navigate(Screen.DiscoverySources.route)
                    },
                    onOpenProfiles = { navController.navigate(Screen.Profiles.route) },
                    onOpenBackup = { navController.navigate(Screen.Backup.route) },
                    onOpenLicenses = { navController.navigate(Screen.Licenses.route) },
                    onOpenSourcePriority = {
                        navController.navigate(Screen.SourcePriority.createRoute())
                    },
                )
            }
            composable(Screen.Backup.route) {
                org.readaloud.app.ui.screens.portability.BackupScreen()
            }
            composable(Screen.Licenses.route) {
                org.readaloud.app.ui.screens.settings.LicensesScreen()
            }
            // D02: the Discovery sources destination (provider participation
            // controls). The push/pop return path is the shell back arrow and
            // the system back - never a tab reselection.
            composable(Screen.DiscoverySources.route) {
                org.readaloud.app.ui.screens.settings.DiscoverySourcesScreen()
            }
            composable(
                route = Screen.SourcePriority.route,
                arguments = listOf(navArgument("category") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                }),
            ) { entry ->
                val category = ListeningCategory.entries.firstOrNull {
                    it.name == entry.arguments?.getString("category")
                }
                org.readaloud.app.ui.screens.settings.SourcePriorityScreen(
                    category = category,
                    onOpenCategory = { navController.navigate(Screen.SourcePriority.createRoute(it)) },
                )
            }
            composable(Screen.Following.route) {
                FollowingScreen(onBack = { navController.popBackStack() })
            }
            composable(Screen.Updates.route) {
                UpdatesScreen(
                    onBookClick = { book -> openBook(book.id, book.source.name) },
                )
            }
            composable(Screen.Trash.route) {
                TrashScreen(
                    onBookClick = { book -> openBook(book.id, book.source.name) },
                )
            }
            composable(
                route = Screen.ShelfList.route,
                arguments = listOf(navArgument("shelfType") { type = NavType.StringType }),
            ) {
                val shelfKey = it.arguments?.getString("shelfType")
                if (shelfKey?.substringBefore(':') == org.readaloud.app.domain.model.ShelfType.POPULAR.name) {
                    val homeEntry = remember(it) {
                        runCatching { navController.getBackStackEntry(Screen.Home.route) }.getOrNull()
                    }
                    val homeState = if (homeEntry != null) {
                        val home: org.readaloud.app.ui.screens.home.HomeViewModel = androidx.hilt.navigation.compose.hiltViewModel(
                            homeEntry,
                        )
                        home.uiState.collectAsStateWithLifecycle().value
                    } else {
                        null
                    }
                    val shelf = homeState?.shelves?.firstOrNull { shelf ->
                        shelf.key == shelfKey
                    }
                    org.readaloud.app.ui.screens.shelflist.PopularShelfList(
                        shelf = shelf,
                        onBookClick = { book -> openBook(book.id, book.source.name) },
                    )
                } else {
                    ShelfListScreen(onBookClick = { book -> openBook(book.id, book.source.name) })
                }
            }
            composable(
                route = Screen.SeriesDetail.route,
                arguments = listOf(
                    navArgument("source") { type = NavType.StringType },
                    navArgument("seriesId") { type = NavType.StringType },
                    navArgument("seriesName") { type = NavType.StringType },
                    navArgument("originBookId") {
                        type = NavType.StringType
                        nullable = true
                        defaultValue = null
                    },
                ),
            ) { entry ->
                val sourceName = entry.arguments?.getString("source").orEmpty()
                val seriesName = entry.arguments?.getString("seriesName").orEmpty()
                SeriesDetailScreen(
                    originBookId = entry.arguments?.getString("originBookId"),
                    onImportedBook = { navController.navigate(Screen.LibraryHolding.createRoute(it)) },
                    onBookClick = { book -> openBook(book.id, book.source.name) },
                    onFindBook = { volume ->
                        navController.navigate(Screen.SeriesSearch.createRoute(sourceName, "$seriesName $volume"))
                    },
                )
            }
            composable(
                route = Screen.Entity.route,
                arguments = listOf(
                    navArgument("kind") { type = NavType.StringType },
                    navArgument("source") { type = NavType.StringType },
                    navArgument("entityId") { type = NavType.StringType },
                    navArgument("entityName") { type = NavType.StringType },
                ),
            ) {
                EntityScreen(
                    onBookClick = { book -> openBook(book.id, book.source.name) },
                    onSeriesClick = { source, seriesId, seriesName ->
                        navController.navigate(
                            Screen.SeriesDetail.createRoute(source.name, seriesId, seriesName),
                        )
                    },
                )
            }
            composable(
                route = Screen.Work.route,
                arguments = listOf(
                    navArgument("workKey") { type = NavType.StringType },
                    navArgument("title") { type = NavType.StringType },
                    navArgument("author") { type = NavType.StringType },
                    navArgument("year") { type = NavType.StringType },
                    navArgument("provider") { type = NavType.StringType },
                ),
            ) {
                // The metadata-only work page (design 5.4): Find audiobook is
                // an explicit, labelled unified search across enabled sources.
                WorkScreen(
                    onFindBook = { title ->
                        searchViewModel.openWith(query = title)
                        onTabSelected(Screen.Search.route)
                    },
                )
            }
            composable(
                route = Screen.DiscoveryBook.route,
                arguments = listOf(
                    navArgument("indexOrigin") { type = NavType.BoolType; defaultValue = false },
                    navArgument("chartMeasure") { type = NavType.StringType; nullable = true; defaultValue = null },
                    navArgument("chartRank") { type = NavType.IntType; defaultValue = 0 },
                    navArgument("key") { type = NavType.StringType },
                    navArgument("constraints") {
                        type = NavType.StringType
                        nullable = true
                        defaultValue = null
                    },
                ),
            ) { entry ->
                val constraints = RecordingConstraints.decode(entry.arguments?.getString("constraints"))
                org.readaloud.app.ui.screens.discovery.DiscoveryBookScreen(
                    onPlayRecording = { book ->
                        navController.navigate(
                            Screen.Player.createRoute(book.id, book.source.name, play = true, resumeRecording = true),
                        )
                    },
                    onOpenRecording = { book -> openBook(book.id, book.source.name, constraints) },
                    onCheckRecording = { book ->
                        navController.navigate(
                            Screen.BookDetail.createRoute(book.id, book.source.name, constraints, checkAccess = true),
                        )
                    },
                    onOpenSourcePriority = { navController.navigate(Screen.SourcePriority.createRoute()) },
                    onManageSources = { navController.navigate(Screen.DiscoverySources.route) },
                )
            }
            composable(Screen.SavedSearches.route) {
                SavedSearchesScreen(
                    onRerun = { query ->
                        searchViewModel.onRerunSavedQuery(query)
                        onTabSelected(Screen.Search.route)
                    },
                )
            }
            composable(
                route = Screen.BookDetail.route,
                arguments = listOf(
                    navArgument("bookId") { type = NavType.StringType },
                    navArgument("source") { type = NavType.StringType },
                    navArgument("checkAccess") {
                        type = NavType.BoolType
                        defaultValue = false
                    },
                    navArgument("constraints") {
                        type = NavType.StringType
                        nullable = true
                        defaultValue = null
                    },
                ),
            ) { entry ->
                val bookId = entry.arguments?.getString("bookId").orEmpty()
                val sourceName = entry.arguments?.getString("source") ?: BookSource.LIBRIVOX.name
                val constraints = RecordingConstraints.decode(entry.arguments?.getString("constraints"))
                BookDetailScreen(
                    onWhereToListen = { book ->
                        navController.navigate(
                            Screen.DiscoveryBook.createRoute("rec:${book.source.name}:${book.id}", constraints),
                        )
                    },
                    onRecordingClick = { book -> openBook(book.id, book.source.name, constraints) },
                    onSeriesClick = { book ->
                        val seriesName = book.seriesName?.takeIf(String::isNotBlank)
                        if (seriesName != null) {
                            val seriesId = book.seriesId?.takeIf(String::isNotBlank)
                            navController.navigate(
                                if (seriesId != null) {
                                    Screen.SeriesDetail.createRoute(book.source.name, seriesId, seriesName, book.id)
                                } else {
                                    Screen.SeriesSearch.createRoute(book.source.name, seriesName)
                                },
                            )
                        }
                    },
                    onPlayClick = { chapterId, positionMs ->
                        // F2.4: the Player route carries the request; the
                        // PlayerViewModel sends PLAY_BOOK through its own
                        // controller after it connects. A fresh book (no saved
                        // position) still carries the request: play THIS book.
                        navController.navigate(
                            Screen.Player.createRoute(
                                bookId,
                                sourceName,
                                chapterId,
                                positionMs ?: -1L,
                                play = true,
                            )
                        )
                    },
                )
            }
            composable(
                route = Screen.Player.route,
                arguments = listOf(
                    navArgument("bookId") { type = NavType.StringType },
                    navArgument("source") { type = NavType.StringType },
                    navArgument("chapterId") {
                        type = NavType.StringType
                        nullable = true
                        defaultValue = null
                    },
                    navArgument("positionMs") {
                        type = NavType.LongType
                        defaultValue = -1L
                    },
                    navArgument("play") {
                        type = NavType.BoolType
                        defaultValue = false
                    },
                    navArgument("resumeRecording") {
                        type = NavType.BoolType
                        defaultValue = false
                    },
                ),
            ) {
                PlayerScreen(onBack = { navController.popBackStack() })
            }
            composable(Screen.ListingSeries.route) {
                org.readaloud.app.ui.screens.discovery.ListingSeriesScreen { listing ->
                    navController.navigate(Screen.DiscoveryBook.createRoute(
                        "ext:${listing.provider.name}:${listing.storefront}:${listing.listingId}",
                    ))
                }
            }
        }
        }
    }
}