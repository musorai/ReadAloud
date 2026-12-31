// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.search

import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.RecordingConstraints
import org.readaloud.app.domain.model.BrowseSort
import org.readaloud.app.domain.model.CatalogGenres
import org.readaloud.app.domain.model.DiscoveryFocus
import org.readaloud.app.domain.model.DiscoverySort
import org.readaloud.app.domain.model.DurationFacet
import org.readaloud.app.domain.model.EntitySearchResults
import org.readaloud.app.domain.model.IaAudioType
import org.readaloud.app.domain.model.ListeningFacet
import org.readaloud.app.domain.model.MetadataWork
import org.readaloud.app.domain.model.DiscoveryMode
import org.readaloud.app.domain.model.NarrationType
import org.readaloud.app.domain.model.SourceOutcome

enum class SearchStatus { Idle, Loading, Success, Error }

/** Top-level Discover destinations. Private origin and SeriesSearch always use Results/private UI. */
enum class DiscoverPage { LANDING, CATEGORIES, ENTITY_BROWSE, RESULTS }

/** Entity directory entry points from the Discover landing Browse-by grid. */
enum class EntityBrowseKind { SERIES, AUTHORS, NARRATORS }

/**
 * Transient language facet for discovery (design 5.3): PREFERRED applies the
 * stored listening languages, ALL overrides filtering, SELECTED narrows to an
 * explicit set. A preference, not a query filter, stays in settings; this is
 * the per-session choice.
 */
enum class LanguageFacetMode { PREFERRED, ALL, SELECTED }

/** Error kinds mapped to localized strings in the UI (ViewModels stay context-free). */
enum class SearchErrorKind { NETWORK, RATE_LIMITED, GENERIC }

/**
 * Browse-mode ordering. [queryBlank] false means a text query is active and the
 * server's relevance order must stay untouched. Pure so unit tests can exercise it.
 */
internal fun sortedBrowse(
    books: List<Book>,
    sort: BrowseSort,
    queryBlank: Boolean,
): List<Book> = when (sort) {
    BrowseSort.NEWEST -> books
    BrowseSort.TITLE ->
        if (queryBlank) books.sortedBy { it.title.lowercase() } else books
    BrowseSort.AUTHOR ->
        if (queryBlank) books.sortedBy { it.author.lowercase() } else books
}

data class SearchUiState(
    val source: BookSource = BookSource.LIBRIVOX,
    val query: String = "",
    /** Selected genres (multi-select). Empty = text search / browse mode. */
    val activeGenres: Set<String> = emptySet(),
    /** Selected canonical DiscoveryGenres IDs (mutually exclusive with activeGenres). */
    val activeCanonicalGenreIds: Set<String> = emptySet(),
    val status: SearchStatus = SearchStatus.Idle,
    val books: List<Book> = emptyList(),
    val errorKind: SearchErrorKind? = null,
    val canLoadMore: Boolean = false,
    val isLoadingMore: Boolean = false,
    /**
     * The automatic continuation hit its row-less append cap (B11, F7.10
     * review): the BOOKS list shows a manual "Load more" button instead of
     * the spinner; tapping it resets the cap and loads the next page.
     */
    val loadMoreBlocked: Boolean = false,
    /**
     * Review round 5, MAJOR 2: an APPEND whose sources ALL failed. The list
     * stays on screen (it is real), a footer names the failure and offers a
     * "Load more" retry that continues with the cursors already kept.
     */
    val appendError: SearchErrorKind? = null,
    /** B3 streaming: sources still being searched while this snapshot shows. */
    val pendingSources: List<BookSource> = emptyList(),
    /** Review round 6: false while the page is INCOMPLETE - gates the empty
     *  state, the Expand prompt and the spinner even when pendingSources is
     *  momentarily empty (between the last source and the entity fan-out). */
    val pageComplete: Boolean = true,
    val bookmarkedKeys: Set<String> = emptySet(),
    val displayedRecordingConstraints: RecordingConstraints = RecordingConstraints(),
    /** Legacy morph field visibility (still read by SavedSearchMapper and SeriesSearch/private UI). */
    val searchVisible: Boolean = false,
    /** Current public Discover page. */
    val page: DiscoverPage = DiscoverPage.LANDING,
    /** Active entity directory kind when [page] is ENTITY_BROWSE. */
    val entityBrowseKind: EntityBrowseKind? = null,
    val browseSort: BrowseSort = BrowseSort.NEWEST,
    /** A server URL is configured; the dropdown offers the server source only then. */
    val serverConfigured: Boolean = false,
    /** Sources enabled for discovery (settings); the dropdown offers these only. */
    val enabledSources: List<BookSource> = BookSource.entries.toList(),
    /** No source enabled: the screen shows a manage-sources notice, not a spinner. */
    val zeroSourcesEnabled: Boolean = false,
    /**
     * Internet Archive audio-type preference (owner decision 2026-12-06).
     * AUDIOBOOKS ranks tagged audiobooks first and appends untagged audio;
     * PODCASTS filters to IA's podcast subject marker. Query-mode only.
     */
    val iaAudioType: IaAudioType = IaAudioType.ALL,
    /**
     * Entity-grouped results for the active text query (Phase 12), null when the
     * source has no entity search or the query is not a text search. Failures are
     * carried per source; a failing source never blanks the others.
     */
    val entityResults: EntitySearchResults? = null,
    /** Per-source outcomes of the last federated query (coverage banner). */
    val outcomes: List<SourceOutcome> = emptyList(),
    /** The query was scoped to disabled or unconfigured sources (design 7.1). */
    val scopeNote: String? = null,
    /** A facet cannot be enforced everywhere (design 5.3 coverage note). */
    val coverageNote: String? = null,
    /** Transient source facet; empty = all enabled sources. */
    val sourceScope: List<BookSource> = emptyList(),
    val privateOrigin: Boolean = false,
    val publicLookupInProgress: Boolean = false,
    /** Transient language facet (design 5.3); PREFERRED is the default. */
    val languageMode: LanguageFacetMode = LanguageFacetMode.PREFERRED,
    val languageSelected: List<String> = emptyList(),
    /** Result grouping; type tabs narrow results, not providers. */
    val focus: DiscoveryFocus = DiscoveryFocus.ALL,
    /** Browse vocabulary union across the enabled sources (genre chips). */
    val genreOptions: List<Pair<String, String>> = emptyList(),
    /** Local facets filtered the merged page (design 5.3 coverage honesty). */
    val localFacetCoverage: Boolean = false,
    /** Results served from cache while offline; never labelled confirmed live. */
    val resultsCached: Boolean = false,
    /** F5 review fix 2: cache HITS while online (noted, not "offline"). */
    val resultsFromCache: Boolean = false,
    /** F5 review fix 8: at least one source's page reported itself partial. */
    val partialSources: Boolean = false,
    /** Filter-sheet facets (design 5.3); defaults mean "no filter". */
    val durationFacet: DurationFacet = DurationFacet.ANY,
    val listeningFacet: ListeningFacet = ListeningFacet.ANY,
    /** HUMAN excludes synthetic and keeps unknown; null keeps everything. */
    val narrationFacet: NarrationType? = null,
    val sortFacet: DiscoverySort = DiscoverySort.RELEVANCE,
    /** Recent queries: local, bounded, clearable (design 5.2 autocomplete v1). */
    val recentQueries: List<String> = emptyList(),
    /**
     * Discovery mode (design 5.4): AVAILABLE (default, availability-first) or
     * EXPANDED (explicit user action only - never automatic, including on
     * source failure). Switching back removes the metadata-only results.
     */
    val discoveryMode: DiscoveryMode = DiscoveryMode.AVAILABLE,
    /** Metadata-only works for the expanded query, in a distinct section. */
    val expandedWorks: List<MetadataWork> = emptyList(),
    val expandedLoading: Boolean = false,
    /** The external metadata service failed; recording results are retained. */
    val expandedFailed: Boolean = false,
    /** One-time disclosure dialog on first expanded use (per-query consent). */
    val showExpansionDisclosure: Boolean = false,
    /** Personal-only scope: confirm before the query leaves for a public service. */
    val showPrivateScopeConfirm: Boolean = false,
    // --- External submitted-search stream (discovery design section 3) ---
    /** The first-submission disclosure is on screen and holds the external call. */
    val externalDisclosureVisible: Boolean = false,
    /** Per-query scope chip: Connected only cancels/skips the external stream. */
    val externalScopeConnectedOnly: Boolean = false,
    /** Verified external listings, streamed per provider as they land. */
    val externalListings: List<org.readaloud.app.domain.model.ExternalListing> = emptyList(),
    /** Per-provider external coverage (independent of connected outcomes). */
    val externalOutcomes: List<org.readaloud.app.domain.model.ExternalProviderOutcome> = emptyList(),
) {
    /** External providers still running for this query. */
    val externalPending: Int get() = externalOutcomes.count { it.status == org.readaloud.app.domain.model.ExternalProviderStatus.PENDING }

    /** External providers that failed (partial-failure line + Retry). */
    val externalFailures: List<org.readaloud.app.domain.model.ExternalProviderOutcome>
        get() = externalOutcomes.filter { it.status == org.readaloud.app.domain.model.ExternalProviderStatus.UNAVAILABLE }
    /** Count of non-default facets for the Filters chip summary. */
    fun activeFacetCount(): Int {
        var n = 0
        if (languageMode != LanguageFacetMode.PREFERRED) n++
        if (sourceScope.isNotEmpty()) n++
        if (activeGenres.isNotEmpty() || activeCanonicalGenreIds.isNotEmpty()) n++
        if (durationFacet != DurationFacet.ANY) n++
        if (listeningFacet != ListeningFacet.ANY) n++
        if (narrationFacet != null) n++
        if (sortFacet != DiscoverySort.RELEVANCE) n++
        return n
    }
    fun isBookmarked(book: Book) = bookmarkKey(book) in bookmarkedKeys

    /**
     * Display order for the list. Browse mode (blank query) applies [browseSort]
     * over the books loaded so far; new pages merge in and re-sort. Text queries
     * keep relevance order untouched.
     */
    /**
     * Display order. Federated browse merges per-source feeds; the persisted
     * browse sort applies to the merged list (text queries keep merge order).
     */
    fun displayBooks(): List<Book> =
        if (sortFacet == DiscoverySort.RELEVANCE) {
            sortedBrowse(books, browseSort, query.isBlank())
        } else {
            books
        }

    companion object {
        const val PAGE_SIZE = 20
        fun bookmarkKey(book: Book) = "${book.source.name}:${book.id}"
    }
}

/**
 * Verified-working genre names only - the LibriVox API 500s on unknown genres
 * (Mystery, Adventure, Children, Thriller, Fantasy, Horror, Classic, Travel,
 * Crime, Essay, Short Story, Play, Novel all confirmed 500 on 2026-12-05).
 * This list is the verified set from live probes; re-probe before extending.
 */
/** Alias kept for callers; the canonical list lives in the domain. */
val VERIFIED_GENRES: List<String>
    get() = CatalogGenres.LIBRIVOX_VERIFIED

/**
 * akniga.org sections (slug -> display label). Labels are the site's own Russian
 * names - shown in the original language, not translated. Scraped from
 * https://akniga.org/sections/ on 2026-12-05; section pages use the same card
 * structure as search with pagination at /section/{slug}/pageN/.
 */
val AKNINGA_SECTIONS: List<Pair<String, String>> =
    CatalogGenres.AKNINGA_SECTIONS

/**
 * F7.2: re-sorts the MERGED, workKey-deduplicated list under the active sort
 * facet (review round 3, B1 tests). Each federated page sorts only itself;
 * after an append the union must be re-sorted, or a later page's smaller
 * titles stay stuck at the bottom. RELEVANCE keeps the merge order.
 */
internal fun reSortMerged(books: List<Book>, sort: DiscoverySort): List<Book> = when (sort) {
    DiscoverySort.TITLE -> books.sortedBy { it.title.lowercase() }
    DiscoverySort.AUTHOR -> books.sortedBy { it.author.lowercase() }
    DiscoverySort.DURATION ->
        books.sortedWith(compareBy({ it.durationMs == null }, { it.durationMs ?: 0L }))
    DiscoverySort.RECENT ->
        books.sortedWith(compareBy({ it.addedAt == null }, { -(it.addedAt ?: 0L) }))
    DiscoverySort.RELEASE ->
        books.sortedWith(compareBy({ it.releaseDate == null }, { -(it.releaseDate ?: 0L) }))
    else -> books
}

/**
 * F7.2: merges an APPENDED federated page into what is on screen -
 * de-duplicated on BOTH identities (review round 4, item 4): a work's
 * [Book.workKey] when known, AND the recording identity "source:id". An
 * appended copy that matches either an already-present entry is dropped -
 * the same recording with a workKey on one page and without on the other
 * must never survive twice (duplicate LazyColumn keys crash Compose). The
 * union is then re-sorted under the active sort facet (each page sorts only
 * itself).
 */
internal fun mergeAppendedPage(
    previous: List<Book>,
    next: List<Book>,
    sort: DiscoverySort,
): List<Book> {
    val seenWorkKeys = mutableSetOf<String>()
    val seenRecordings = mutableSetOf<String>()
    val merged = mutableListOf<Book>()
    for (book in previous + next) {
        val workKey = book.workKey?.takeIf { it.isNotBlank() }
        val recording = "${book.source.name}:${book.id}"
        if (workKey != null && !seenWorkKeys.add(workKey)) continue
        if (!seenRecordings.add(recording)) continue
        merged.add(book)
    }
    return reSortMerged(merged, sort)
}
