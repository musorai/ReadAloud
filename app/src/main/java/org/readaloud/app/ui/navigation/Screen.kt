package org.readaloud.app.ui.navigation

/**
 * Navigation routes (Phase 8 redesign).
 *
 * Tabs: Home (start), Search, Library. Download management lives inside
 * Library's Downloaded tab - there is no separate Downloads route.
 *
 * Pushed flows (no bottom bar interaction): BookDetail, Player, Settings.
 * The player and settings screens hide the bottom bar entirely.
 */
sealed class Screen(val route: String) {
    data object Home : Screen("home")
    data object Search : Screen("search")
    data object Library : Screen("library")

    data object BookDetail : Screen("book/{bookId}/{source}") {
        fun createRoute(bookId: String, source: String): String = "book/$bookId/$source"
    }

    /**
     * The Player route carries the request (review remediation plan F2.4):
     * book id and source in the path; `play` marks an explicit play request,
     * with optional chapter id and position. Routes WITHOUT `play=true` only
     * SHOW the live session (mini-player open) and restore the last book on a
     * cold open - paused.
     *
     * The chapter id is percent-encoded with '+' escaped to %20: URLEncoder's
     * space-as-'+' is a FORM convention - Navigation's query decoding turns
     * %20 into a space but leaves a literal '+' alone, so an Internet Archive
     * chapter id with spaces would miss and Resume would play chapter 1 at
     * chapter N's position (F2 review finding 1).
     */
    data object Player : Screen("player/{bookId}/{source}?chapterId={chapterId}&positionMs={positionMs}&play={play}") {
        fun createRoute(
            bookId: String,
            source: String,
            chapterId: String? = null,
            positionMs: Long = -1L,
            play: Boolean = false,
        ): String {
            val base = "player/$bookId/$source"
            if (!play && chapterId == null && positionMs < 0) return base
            val encodedChapterId = chapterId
                ?.let { java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
                .orEmpty()
            return "$base?chapterId=$encodedChapterId&positionMs=$positionMs&play=$play"
        }
    }

    data object Settings : Screen("settings")

    /** Phase 12: follow management, pushed from Library. */
    data object Following : Screen("following")

    /** Phase 12: saved-search management, pushed from Library. */
    data object SavedSearches : Screen("saved-searches")

    /** Phase 15: the consolidated updates feed, pushed from Library. */
    data object Updates : Screen("updates")

    /** Continue-listing removal (design 2.2): the trash, pushed from Library. */
    data object Trash : Screen("trash")

    /** Phase 11 completion: a lane's full list ("See all"), pushed from Home. */
    data object ShelfList : Screen("shelf-list/{shelfType}") {
        fun createRoute(shelfType: String): String = "shelf-list/$shelfType"
    }

    /** Phase 12: entity page (author/series/narrator/genre); ids are URL-encoded. */
    data object Entity : Screen("entity/{kind}/{source}/{entityId}/{entityName}") {
        fun createRoute(kind: String, source: String, entityId: String, entityName: String): String =
            "entity/$kind/$source/" +
                java.net.URLEncoder.encode(entityId, "UTF-8") + "/" +
                java.net.URLEncoder.encode(entityName, "UTF-8")
    }

    /**
     * Expanded discovery (unified catalogue design 5.4): a metadata-only work
     * page. No play/resume/download/copy/narrator/duration/progress affordances
     * exist here unless a real recording supports them (U6 tracking aside).
     */
    data object Work : Screen("work/{workKey}/{title}/{author}/{year}/{provider}") {
        fun createRoute(
            workKey: String,
            title: String,
            author: String?,
            year: Int?,
            provider: String,
        ): String = "work/" +
            java.net.URLEncoder.encode(workKey, "UTF-8") + "/" +
            java.net.URLEncoder.encode(title, "UTF-8") + "/" +
            java.net.URLEncoder.encode(author.orEmpty(), "UTF-8") + "/" +
            (year?.toString().orEmpty()) + "/" +
            java.net.URLEncoder.encode(provider, "UTF-8")
    }

    /** Phase 13: series detail; ids are URL-encoded. */
    data object SeriesDetail : Screen("series/{source}/{seriesId}/{seriesName}") {
        fun createRoute(source: String, seriesId: String, seriesName: String): String =
            "series/$source/" +
                java.net.URLEncoder.encode(seriesId, "UTF-8") + "/" +
                java.net.URLEncoder.encode(seriesName, "UTF-8")
    }

    companion object {
        /** Bottom-bar tab routes, in display order. */
        val TABS = listOf(Home, Search, Library)
        val TAB_ROUTES = TABS.map { it.route }.toSet()
    }
}