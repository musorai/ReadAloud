package org.readaloud.app.ui.navigation

/**
 * Top-level and detail routes for the app. Detail routes (book detail, player) are
 * added in Phase 2/3 of IMPLEMENTATION_PLAN.md.
 */
sealed class Screen(val route: String) {
    data object Search : Screen("search")
    data object Library : Screen("library")
    data object Downloads : Screen("downloads")
    data object Settings : Screen("settings")
}