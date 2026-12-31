// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.navigation

import android.net.Uri
import org.readaloud.app.domain.model.RecordingConstraints
import org.readaloud.app.domain.model.ListeningCategory

/**
 * Navigation routes (Phase 8 redesign).
 *
 * Tabs: Home (start), Search, Library. Download management lives inside
 * Library's Downloaded tab - there is no separate Downloads route.
 *
 * Pushed flows (no bottom bar interaction): BookDetail, Player, Settings.
 * The player and settings screens hide the bottom bar entirely.
 *
 * F7.10 (M38): free-text path arguments are encoded with [Uri.encode] (never
 * the form-encoding URLEncoder, whose space-to-`+` rule corrupts titles once
 * Navigation has decoded the argument once). The receiving ViewModels read
 * the already-decoded values - there is no second decode.
 */
sealed class Screen(val route: String) {
    data object Home : Screen("home")
    data object Search : Screen("search")
    data object Charts : Screen("discover/charts?market={market}&measure={measure}") {
        fun createRoute(market: String, measure: String) =
            "discover/charts?market=${encodeRouteArg(market)}&measure=${encodeRouteArg(measure)}"
        const val overview = "discover/charts"
    }
    data object SourceCharts : Screen("discover/source-charts?source={source}&measure={measure}") {
        fun createRoute(source: String? = null, measure: String? = null): String {
            val extras = buildList {
                if (source != null) add("source=${encodeRouteArg(source)}")
                if (measure != null) add("measure=${encodeRouteArg(measure)}")
            }
            return if (extras.isEmpty()) "discover/source-charts"
            else "discover/source-charts?" + extras.joinToString("&")
        }
    }
    data object DiscoverCollection : Screen("discover/collection/{collectionId}?market={market}") {
        fun createRoute(collectionId: String, market: String? = null): String {
            val base = "discover/collection/${encodeRouteArg(collectionId)}"
            return if (market.isNullOrBlank()) base else "$base?market=${encodeRouteArg(market)}"
        }
    }
    data object Profiles : Screen("discover/profiles")
    data object ProfileEdit : Screen("discover/edit-profile?id={profileId}&copy={duplicateId}&filters={profileFilters}&text={profileText}&maxMinutes={profileMaxMinutes}&sortByTitle={profileSortByTitle}") {
        fun createRoute(profileId: String? = null, duplicateId: String? = null): String = when {
            profileId != null -> "discover/edit-profile?id=${encodeRouteArg(profileId)}"
            duplicateId != null -> "discover/edit-profile?copy=${encodeRouteArg(duplicateId)}"
            else -> "discover/edit-profile"
        }

        fun fromPicks(profileId: String, text: String, maxMinutes: Int?, sortByTitle: Boolean): String {
            val limit = maxMinutes?.let { "&maxMinutes=$it" }.orEmpty()
            return "discover/edit-profile?copy=${encodeRouteArg(profileId)}&text=${encodeRouteArg(text)}&sortByTitle=$sortByTitle$limit"
        }

        fun fromCatalogue(filters: RecordingConstraints, text: String): String =
            "discover/edit-profile?filters=${encodeRouteArg(filters.encode())}&text=${encodeRouteArg(text.take(300))}"
    }
    data object Picks : Screen("discover/picks?profileId={profileId}") {
        fun createRoute(profileId: String? = null): String =
            if (profileId == null) "discover/picks" else "discover/picks?profileId=${encodeRouteArg(profileId)}"
    }
    data object Library : Screen("library")
    data object ListenAgain : Screen("listen-again")
    data object MyBooks : Screen("my-books")
    data object SeriesSearch : Screen("series-search/{source}/{lookup}") {
        fun createRoute(source: String, lookup: String): String = "series-search/$source/${encodeRouteArg(lookup)}"
    }

    data object LibraryHolding : Screen("my-books/{holdingId}") {
        fun createRoute(holdingId: String): String = "my-books/${encodeRouteArg(holdingId)}"
    }
    data object ImportBooks : Screen("import-books?sharedImport={sharedImport}") {
        fun createRoute(sharedImport: Uri? = null): String =
            if (sharedImport == null) "import-books"
            else "import-books?sharedImport=${encodeRouteArg(sharedImport.toString())}"
    }

    data object BookDetail : Screen("book/{bookId}/{source}?constraints={constraints}&checkAccess={checkAccess}") {
        fun createRoute(
            bookId: String,
            source: String,
            constraints: RecordingConstraints = RecordingConstraints(),
            checkAccess: Boolean = false,
        ): String {
            val route = withRecordingConstraints("book/${encodeRouteArg(bookId)}/$source", constraints)
            if (!checkAccess) return route
            val separator = if ('?' in route) '&' else '?'
            return "$route${separator}checkAccess=true"
        }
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
    data object Player : Screen("player/{bookId}/{source}?chapterId={chapterId}&positionMs={positionMs}&play={play}&resumeRecording={resumeRecording}") {
        fun createRoute(
            bookId: String,
            source: String,
            chapterId: String? = null,
            positionMs: Long = -1L,
            play: Boolean = false,
            resumeRecording: Boolean = false,
        ): String {
            val base = "player/${encodeRouteArg(bookId)}/$source"
            if (!play && chapterId == null && positionMs < 0) return base
            val encodedChapterId = chapterId?.let(::encodeRouteArg).orEmpty()
            val resumeArg = if (resumeRecording) "&resumeRecording=true" else ""
            return "$base?chapterId=$encodedChapterId&positionMs=$positionMs&play=$play$resumeArg"
        }
    }

    data object Settings : Screen("settings")
    data object Backup : Screen("settings/backup")
    data object Licenses : Screen("settings/licenses")

    data object SourcePriority : Screen("settings/source-priority?category={category}") {
        fun createRoute(category: ListeningCategory? = null): String =
            if (category == null) "settings/source-priority"
            else "settings/source-priority?category=${category.name}"
    }

    /**
     * D02 (plan "Admissible change order"): the Discovery sources
     * destination - the first working Settings sub-screen. Pushed from
     * Settings (and from the Discover manage-sources CTA); it hosts the
     * existing per-provider discovery controls with a return path, so its
     * push/pop never touches the tab stack.
     */
    data object DiscoverySources : Screen("settings/discovery-sources")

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
        fun createRoute(shelfType: String): String = "shelf-list/${encodeRouteArg(shelfType)}"
    }

    /** Phase 12: entity page (author/series/narrator/genre); ids are URI-encoded. */
    data object Entity : Screen("entity/{kind}/{source}/{entityId}/{entityName}") {
        fun createRoute(kind: String, source: String, entityId: String, entityName: String): String =
            "entity/$kind/$source/" +
                Uri.encode(entityId) + "/" +
                Uri.encode(entityName)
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
            Uri.encode(workKey) + "/" +
            Uri.encode(title) + "/" +
            Uri.encode(author.orEmpty()) + "/" +
            (year?.toString().orEmpty()) + "/" +
            Uri.encode(provider)
    }

    /** Phase 13: series detail; ids are URI-encoded. */
    data object ListingSeries : Screen("listing-series/{market}/{id}/{origin}/{name}") {
        fun routeFor(market: String, id: String, origin: String, name: String) =
            "listing-series/$market/${Uri.encode(id)}/${Uri.encode(origin)}/${Uri.encode(name)}"
    }

    data object SeriesDetail : Screen("series/{source}/{seriesId}/{seriesName}?originBookId={originBookId}") {
        fun createRoute(source: String, seriesId: String, seriesName: String, originBookId: String? = null): String =
            "series/$source/" + Uri.encode(seriesId) + "/" + Uri.encode(seriesName) +
                (originBookId?.let { "?originBookId=${Uri.encode(it)}" } ?: "")
    }

    /**
     * Discovery shared book view (discovery design section 5): one route for
     * a typed identity key — `work:{namespace}:{id}`, `rec:{source}:{id}` or
     * `ext:{provider}:{storefront}:{listingId}`. Restores from local
     * metadata or a bounded refresh; existing recording links keep going to
     * the recording detail route.
     */
    data object DiscoveryBook : Screen("discovery-book/{key}?constraints={constraints}&indexOrigin={indexOrigin}&measure={chartMeasure}&rank={chartRank}") {
        fun createRoute(
            key: String,
            constraints: RecordingConstraints = RecordingConstraints(),
            indexOrigin: Boolean = false,
            chartMeasure: String? = null,
            chartRank: Int? = null,
        ): String {
            val route = withRecordingConstraints("discovery-book/${encodeRouteArg(key)}", constraints)
            val extras = buildList {
                if (indexOrigin) add("indexOrigin=true")
                if (chartMeasure != null) add("measure=${encodeRouteArg(chartMeasure)}")
                if (chartRank != null) add("rank=$chartRank")
            }
            if (extras.isEmpty()) return route
            val separator = if ('?' in route) '&' else '?'
            return route + separator + extras.joinToString("&")
        }
    }

    companion object {
        private fun withRecordingConstraints(base: String, constraints: RecordingConstraints): String =
            if (constraints == RecordingConstraints()) base
            else "$base?constraints=${encodeRouteArg(constraints.encode())}"

        private fun encodeRouteArg(value: String): String =
            java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")

        /**
         * Bottom-bar tabs, in display order. Lazy by construction: the
         * companion must never read the tab instances while one of their own
         * class initialisations is in progress (a first `Screen` access
         * THROUGH a tab object would otherwise see null instances - F7.10).
         */
        val TABS: List<Screen> by lazy { listOf(Home, Search, Library) }
        val TAB_ROUTES: Set<String> by lazy { TABS.map { it.route }.toSet() }
    }
}