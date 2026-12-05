package org.readaloud.app.ui.navigation

/**
 * Routes for the app. Player route is added in Phase 3 per IMPLEMENTATION_PLAN.md.
 */
sealed class Screen(val route: String) {
    data object Search : Screen("search")
    data object Library : Screen("library")
    data object Downloads : Screen("downloads")
    data object Settings : Screen("settings")

    data object BookDetail : Screen("book/{bookId}/{source}") {
        fun createRoute(bookId: String, source: String): String = "book/$bookId/$source"
    }

    data object Player : Screen("player/{bookId}/{source}") {
        fun createRoute(bookId: String, source: String): String = "player/$bookId/$source"
    }
}