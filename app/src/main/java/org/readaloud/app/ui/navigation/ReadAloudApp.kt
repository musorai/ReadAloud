package org.readaloud.app.ui.navigation

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import org.readaloud.app.R
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.service.PlaybackService
import org.readaloud.app.ui.screens.PlaceholderScreen
import org.readaloud.app.ui.screens.detail.BookDetailScreen
import org.readaloud.app.ui.screens.downloads.DownloadsScreen
import org.readaloud.app.ui.screens.library.LibraryScreen
import org.readaloud.app.ui.screens.player.PlayerScreen
import org.readaloud.app.ui.screens.search.SearchScreen
import org.readaloud.app.ui.screens.settings.SettingsScreen

/**
 * App shell: bottom navigation (Search / Library / Downloads) with a settings
 * action in the top bar. Screens are placeholders until their implementation phases.
 */
@Composable
fun ReadAloudApp() {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination

    val topBars = mapOf(
        Screen.Search.route to stringResource(R.string.nav_search),
        Screen.Library.route to stringResource(R.string.nav_library),
        Screen.Downloads.route to stringResource(R.string.nav_downloads),
        Screen.Settings.route to stringResource(R.string.nav_settings),
    )

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(topBars[currentDestination?.route] ?: stringResource(R.string.app_name))
                },
                actions = {
                    if (currentDestination?.route != Screen.Settings.route) {
                        IconButton(
                            onClick = { navController.navigateToSettings() },
                            modifier = Modifier.testTag("nav.settings"),
                        ) {
                            Icon(Icons.Filled.Settings, contentDescription = stringResource(R.string.nav_settings))
                        }
                    }
                },
            )
        },
        bottomBar = {
            NavigationBar {
                val items = listOf(
                    Triple(Screen.Search, Icons.Filled.Search, stringResource(R.string.nav_search)),
                    Triple(Screen.Library, Icons.Filled.Star, stringResource(R.string.nav_library)),
                    Triple(Screen.Downloads, Icons.Filled.Download, stringResource(R.string.nav_downloads)),
                )
                items.forEach { (screen, icon, label) ->
                    val selected = currentDestination?.hierarchy?.any { it.route == screen.route } == true
                    NavigationBarItem(
                        selected = selected,
                        onClick = {
                            navController.navigate(screen.route) {
                                popUpTo(navController.graph.findStartDestination().id) {
                                    saveState = true
                                }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        icon = { Icon(icon, contentDescription = label) },
                        label = { Text(label) },
                        modifier = Modifier.testTag("nav.${screen.route.lowercase()}"),
                    )
                }
            }
        },
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = Screen.Search.route,
            modifier = Modifier.padding(innerPadding),
        ) {
            composable(Screen.Search.route) {
                SearchScreen(
                    onBookClick = { book ->
                        navController.navigate(
                            Screen.BookDetail.createRoute(book.id, book.source.name)
                        )
                    },
                )
            }
            composable(Screen.Library.route) {
                LibraryScreen(
                    onBookClick = { book ->
                        navController.navigate(
                            Screen.BookDetail.createRoute(book.id, book.source.name)
                        )
                    },
                )
            }
            composable(Screen.Downloads.route) {
                DownloadsScreen(
                    onBookClick = { book ->
                        navController.navigate(
                            Screen.BookDetail.createRoute(book.id, book.source.name)
                        )
                    },
                )
            }
            composable(Screen.Settings.route) {
                SettingsScreen()
            }
            composable(
                route = Screen.BookDetail.route,
                arguments = listOf(
                    navArgument("bookId") { type = NavType.StringType },
                    navArgument("source") { type = NavType.StringType },
                ),
            ) { entry ->
                val context = LocalContext.current
                val bookId = entry.arguments?.getString("bookId").orEmpty()
                val sourceName = entry.arguments?.getString("source") ?: BookSource.LIBRIVOX.name
                BookDetailScreen(
                    onPlayClick = { chapterId, positionMs ->
                        val source = runCatching { BookSource.valueOf(sourceName) }
                            .getOrDefault(BookSource.LIBRIVOX)
                        PlaybackService.startPlayback(
                            context = context,
                            bookId = bookId,
                            source = source,
                            chapterId = chapterId,
                            startPositionMs = positionMs ?: -1L,
                        )
                        navController.navigate(Screen.Player.createRoute(bookId, sourceName))
                    },
                )
            }
            composable(
                route = Screen.Player.route,
                arguments = listOf(
                    navArgument("bookId") { type = NavType.StringType },
                    navArgument("source") { type = NavType.StringType },
                ),
            ) {
                PlayerScreen()
            }
        }
    }
}

private fun androidx.navigation.NavController.navigateToSettings() {
    navigate(Screen.Settings.route) { launchSingleTop = true }
}