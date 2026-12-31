// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.testing

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

// (map/update imported above for the live positions flow)
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.ListeningCategory
import org.readaloud.app.domain.model.CacheStats
import org.readaloud.app.domain.model.Chapter
import org.readaloud.app.domain.model.ContinueItem
import org.readaloud.app.domain.model.DownloadWorkUi
import org.readaloud.app.domain.model.DownloadedBook
import org.readaloud.app.domain.model.PlaybackPosition
import org.readaloud.app.data.repository.LiveRatingLookup
import org.readaloud.app.domain.model.SearchQuery
import org.readaloud.app.domain.model.SourcePage
import org.readaloud.app.domain.model.SourcePreference
import org.readaloud.app.domain.model.SourceRatingEntry
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.domain.repository.DownloadRepository
import org.readaloud.app.domain.repository.PlaybackRepository
import org.readaloud.app.domain.repository.SettingsRepository

/**
 * In-memory fakes for E2E tests (Task 1.5). Deterministic, no network.
 * Fixtures mirror the shapes the real repositories produce.
 */

class FakeLiveRatingLookup : LiveRatingLookup {
    var litresResult: SourceRatingEntry? = null
    var audibleResult: List<SourceRatingEntry> = emptyList()
    val litresCalls = mutableListOf<Long>()
    val audibleCalls = mutableListOf<Pair<String, List<String>>>()
    val workByTitle = mutableMapOf<String, SourceRatingEntry?>()
    val workTitleCalls = mutableListOf<String>()

    override suspend fun litresRatingById(id: Long): SourceRatingEntry? {
        litresCalls.add(id)
        return litresResult
    }

    override suspend fun audibleRatingsByAsins(
        storefront: String,
        asins: List<String>,
    ): List<SourceRatingEntry> {
        audibleCalls.add(storefront to asins)
        return audibleResult
    }

    override suspend fun audibleWorkRatingByTitle(title: String, author: String?, storefront: String): SourceRatingEntry? {
        workTitleCalls += title
        return workByTitle[title]
    }

    fun reset() {
        litresResult = null
        audibleResult = emptyList()
        litresCalls.clear()
        audibleCalls.clear()
        workByTitle.clear()
        workTitleCalls.clear()
    }
}

val fakeBooks = listOf(
    Book(
        id = "book1",
        source = BookSource.LIBRIVOX,
        title = "Test Book One",
        author = "Author A",
        genre = "Drama",
        description = "First test book",
        coverUrl = null,
        durationMs = 600_000,
    ),
    Book(
        id = "book2",
        source = BookSource.AKNINGA,
        title = "Тестовая книга Два",
        author = "Автор Б",
        genre = "Детектив",
        coverUrl = null,
    ),
)

fun fakeChapters(bookId: String, source: BookSource, count: Int = 3): List<Chapter> =
    (1..count).map { i ->
        Chapter(
            id = "$bookId-ch$i",
            bookId = bookId,
            bookSource = source,
            position = i,
            title = "Chapter $i",
            audioUrl = "file:///fake/$bookId/ch$i.mp3",
            durationMs = 180_000,
        )
    }

class FakeBookRepository : BookRepository {
    val books: MutableList<Book> = fakeBooks.toMutableList()
    val bookmarked: MutableSet<String> = mutableSetOf()
    val bookmarkedBooks = MutableStateFlow<List<Book>>(emptyList())
    var searchResults: List<Book> = books
    var detailsToReturn: BookDetails? = null

    /** Every getBookDetails call, in order - the F2.3 rebuild assertions count them. */
    val detailsCalls = mutableListOf<String>()

    /**
     * Optional FULL delegation slot for getBookDetails (review remediation
     * plan F2.9): the offline-download E2E runs the REAL router + LibriVox
     * repository over MockWebServer through this slot; the fake stays only
     * the injection point the service is wired to.
     */
    var detailsDelegate: BookRepository? = null
    var throwOnSearch: Exception? = null
    var throwOnDetails: Exception? = null
    var lastSearchQuery: SearchQuery? = null

    /** Every search() call, in order - lets tests assert multi-genre query fan-out. */
    val searchQueries = mutableListOf<SearchQuery>()

    /**
     * Optional real implementation for the server source (Phase 9 tests): the
     * router fake delegates AUDIOBOOKSHELF to it while public sources stay fake.
     */
    var absDelegate: BookRepository? = null

    /**
     * Optional real implementation for the Internet Archive source (Phase 14
     * tests): delegates INTERNET_ARCHIVE to a repository built against
     * MockWebServer, mirroring [absDelegate].
     */
    var iaDelegate: BookRepository? = null

    /**
     * Per-source federation support (unified catalogue U2): when set, search
     * returns these lists per source (missing source = empty list).
     */
    var perSourceSearch: Map<BookSource, List<Book>>? = null

    /**
     * Per-source PAGE maps (F7.11 load-more): each source maps to its list of
     * pages, indexed by query.page. Unlike [perSourceSearch] (which returns
     * the same list on every call), this serves REAL pages, so a load-more
     * append actually adds rows.
     */
    var perSourcePages: Map<BookSource, List<List<Book>>>? = null

    /** Same for the idle browse feed. */
    var perSourceBrowse: Map<BookSource, List<Book>>? = null

    /**
     * Full SourcePage overrides for the browse feed (scanner tests F8.9): a
     * present entry replaces the whole page for that source, so tests can
     * model `partial` and `fromCache` results, which a bare book list cannot
     * express.
     */
    var perSourceBrowsePages: Map<BookSource, org.readaloud.app.domain.model.SourcePage>? = null

    /** Explicit Litres popularity free feed pages by 0-based page index (default empty). */
    var popularFreeFeedPages: Map<Int, org.readaloud.app.domain.model.SourcePage> = emptyMap()

    /** Sources whose search throws: partial-failure isolation tests. */
    var throwOnSources: Set<BookSource> = emptySet()

    /** Sources whose BROWSE (getNewReleases) throws: scanner failure tests. */
    var throwOnBrowseSources: Set<BookSource> = emptySet()

    /**
     * Sources whose search throws FROM a page onward: later-page failure
     * tests (the outcome-merge regression: a source that succeeded on an
     * earlier page must never be reported unavailable).
     */
    var throwOnSourcesFromPage: Map<BookSource, Int> = emptyMap()

    /** All sources return empty from this page (feed exhaustion after page 1). */
    var searchEmptyFromPage: Int? = null

    fun resetFederation() {
        perSourceSearch = null
        perSourcePages = null
        perSourceBrowse = null
        perSourceBrowsePages = null
        throwOnSources = emptySet()
        throwOnBrowseSources = emptySet()
        throwOnSourcesFromPage = emptyMap()
        searchEmptyFromPage = null
        popularFreeFeedPages = emptyMap()
    }

    override suspend fun search(query: SearchQuery): SourcePage {
        if (query.source == BookSource.ABS_SERVER) {
            absDelegate?.let { return it.search(query) }
        }
        if (query.source == BookSource.INTERNET_ARCHIVE) {
            iaDelegate?.let { return it.search(query) }
        }
        searchQueries.add(query)
        lastSearchQuery = query
        if (query.source in throwOnSources) throw java.io.IOException("source failed")
        val failFrom = throwOnSourcesFromPage[query.source]
        if (failFrom != null && query.page >= failFrom) {
            throw java.io.IOException("source failed on page ${query.page}")
        }
        val emptyFrom = searchEmptyFromPage
        if (emptyFrom != null && query.page >= emptyFrom) {
            // Feed exhaustion is a REAL empty page: full, not partial.
            return SourcePage(books = emptyList())
        }
        perSourcePages?.let { pages ->
            val sourcePages = pages[query.source] ?: emptyList()
            val pageBooks = sourcePages.getOrNull(query.page) ?: emptyList()
            return SourcePage(
                books = pageBooks,
                fullPage = query.page + 1 < sourcePages.size,
            )
        }
        perSourceSearch?.let {
            val books = it[query.source] ?: emptyList()
            return SourcePage(books = books, fullPage = books.size >= query.pageSize)
        }
        throwOnSearch?.let { throw it }
        val books = if (query.query.isBlank()) books else books.filter {
            it.title.contains(query.query, ignoreCase = true) || it.author.contains(query.query, ignoreCase = true)
        }.ifEmpty { books }
        return SourcePage(books = books, fullPage = books.size >= query.pageSize)
    }

    override suspend fun getBookDetails(bookId: String, source: BookSource): BookDetails {
        detailsCalls.add("$source:$bookId")
        detailsDelegate?.let { return it.getBookDetails(bookId, source) }
        if (source == BookSource.ABS_SERVER) {
            absDelegate?.let { return it.getBookDetails(bookId, source) }
        }
        if (source == BookSource.INTERNET_ARCHIVE) {
            iaDelegate?.let { return it.getBookDetails(bookId, source) }
        }
        throwOnDetails?.let { throw it }
        return detailsToReturn ?: BookDetails(
            book = books.first { it.id == bookId && it.source == source },
            chapters = fakeChapters(bookId, source),
        )
    }

    override suspend fun getNewReleases(
        source: BookSource,
        page: Int,
        languageOverride: List<String>?,
    ): SourcePage {
        if (source == BookSource.ABS_SERVER) {
            absDelegate?.let { return it.getNewReleases(source, page) }
        }
        if (source == BookSource.INTERNET_ARCHIVE) {
            iaDelegate?.let { return it.getNewReleases(source, page) }
        }
        perSourceBrowsePages?.let { pages ->
            pages[source]?.let { return it }
        }
        if (source in throwOnBrowseSources) throw java.io.IOException("browse failed")
        perSourceBrowse?.let {
            val books = it[source] ?: emptyList()
            return SourcePage(books = books)
        }
        // Simulate feed exhaustion: page 0 has content, later pages are empty
        // (a real empty page: fullPage = true tells the federation the source
        // is DONE, not that the page was clipped).
        return if (page == 0) {
            SourcePage(books = books, fullPage = true)
        } else {
            SourcePage(books = emptyList(), fullPage = true)
        }
    }

    override suspend fun getPopularFreeFeed(source: BookSource, page: Int): SourcePage {
        if (source != BookSource.LITRES) return SourcePage(books = emptyList())
        return popularFreeFeedPages[page] ?: SourcePage(books = emptyList())
    }

    override fun getBookmarks(): Flow<List<Book>> = bookmarkedBooks

    override suspend fun setBookmarked(book: Book, isBookmarked: Boolean) {
        val key = "${book.source.name}:${book.id}"
        if (isBookmarked) bookmarked.add(key) else bookmarked.remove(key)
        bookmarkedBooks.update { current ->
            if (isBookmarked) (current + book).distinctBy { "${it.source.name}:${it.id}" }
            else current.filterNot { "${it.source.name}:${it.id}" == key }
        }
    }

    override suspend fun getCachedBook(bookId: String, source: BookSource): Book? =
        books.firstOrNull { it.id == bookId && it.source == source }

    override suspend fun getCachedDetails(bookId: String, source: BookSource): BookDetails? =
        books.firstOrNull { it.id == bookId && it.source == source }?.let {
            BookDetails(book = it, chapters = fakeChapters(bookId, source))
        }
}

class FakePlaybackRepository : PlaybackRepository {
    /**
     * Live flow backing the positions map. Tests seed via [seedPosition];
     * collectors (HomeViewModel, MiniPlayerViewModel) re-emit on every change.
     * A snapshot-per-call flow would miss seeds applied after the VM collected
     * (the activity launches before FakeHolder.reset runs).
     */
    private val positionsState = MutableStateFlow<Map<String, PlaybackPosition>>(emptyMap())

    /** Recorded for the restore-on-play assertions (R1). Thread-safe: the service appends from the main thread. */
    val restoreCalls: MutableList<String> =
        java.util.concurrent.CopyOnWriteArrayList()

    /** Position saves the service made. Thread-safe: appended from the main thread, read by index from tests. */
    val saveCalls: MutableList<PlaybackPosition> =
        java.util.concurrent.CopyOnWriteArrayList()

    /**
     * Whether the SESSION HOLDER was still set at each savePosition call, in
     * order (F2 review finding 17): the exit test asserts the exit save ran
     * BEFORE the holder cleared, observed at save time - not afterwards.
     * Wired to the pinned holder in [FakeHolder].
     */
    val holderSetAtSave = mutableListOf<Boolean>()
    var holderStillSet: (() -> Boolean)? = null

    /** Seeded by tests that exercise the Home continue-listening list. */
    val continueItems = MutableStateFlow<List<ContinueItem>>(emptyList())

    fun seedPosition(position: PlaybackPosition) {
        positionsState.update { it + (key(position) to position) }
    }

    fun resetAll() {
        positionsState.value = emptyMap()
        saveCalls.clear()
        holderSetAtSave.clear()
        continueItems.value = emptyList()
        restoreCalls.clear()
    }

    private fun key(p: PlaybackPosition) = "${p.bookSource.name}:${p.bookId}"
    private fun key(bookId: String, source: BookSource) = "${source.name}:$bookId"

    override fun observePosition(bookId: String, source: BookSource): Flow<PlaybackPosition?> =
        positionsState.map { it[key(bookId, source)] }

    override suspend fun getPosition(bookId: String, source: BookSource): PlaybackPosition? =
        positionsState.value[key(bookId, source)]

    override suspend fun savePosition(position: PlaybackPosition) {
        saveCalls.add(position)
        holderSetAtSave.add(holderStillSet?.invoke() ?: true)
        // Behavioral modeling of the R0 preservation upsert: merge the position
        // fields into the existing entry and PRESERVE removedAt when the incoming
        // value is null (position saves never write the mark). Without this an
        // E2E would assert the fake's naivety, not the invariant.
        positionsState.update { current ->
            val k = key(position)
            val existing = current[k]
            val merged = if (existing != null && position.removedAt == null) {
                position.copy(removedAt = existing.removedAt)
            } else {
                position
            }
            current + (k to merged)
        }
    }

    override suspend fun clearPosition(bookId: String, source: BookSource) {
        positionsState.update { it - key(bookId, source) }
    }

    override suspend fun getMostRecentPosition(): PlaybackPosition? =
        positionsState.value.values.maxByOrNull { it.updatedAt }

    override fun observeAllPositions(): Flow<List<PlaybackPosition>> =
        positionsState.map { it.values.toList() }

    override fun observeContinueListening(includeFinished: Boolean): Flow<List<ContinueItem>> =
        // Behavioral modeling: finished items are excluded by default, matching
        // the real repository (R1). Seeded lists carry isFinished as the tests
        // set it; the series planner/detail collectors pass includeFinished = true.
        continueItems.map { items ->
            if (includeFinished) items else items.filter { !it.isFinished }
        }

    // --- Continue-listing removal & trash (R0 compile split; behavior lives
    // in the state below - seeds carry removedAt through positionsState). ---

    override suspend fun removeFromContinue(bookId: String, source: BookSource) {
        val removedAt = System.currentTimeMillis()
        positionsState.update { current ->
            val k = key(bookId, source)
            val existing = current[k] ?: return@update current
            current + (k to existing.copy(removedAt = removedAt))
        }
        // The real repository's ContinueItem JOINs the position table, so a
        // removal flows into the continue observations; mirror it on the
        // seeded items, else the list surfaces (which filter on
        // ContinueItem.position.removedAt) would not see the removal.
        continueItems.update { items ->
            items.map { ci ->
                if (ci.book.id == bookId && ci.book.source == source) {
                    ci.copy(position = ci.position.copy(removedAt = removedAt))
                } else {
                    ci
                }
            }
        }
    }

    override suspend fun restoreFromContinue(bookId: String, source: BookSource) {
        restoreCalls.add(key(bookId, source))
        positionsState.update { current ->
            val k = key(bookId, source)
            val existing = current[k] ?: return@update current
            current + (k to existing.copy(removedAt = null))
        }
        continueItems.update { items ->
            items.map { ci ->
                if (ci.book.id == bookId && ci.book.source == source) {
                    ci.copy(position = ci.position.copy(removedAt = null))
                } else {
                    ci
                }
            }
        }
    }

    override suspend fun permanentlyDelete(bookId: String, source: BookSource) {
        positionsState.update { it - key(bookId, source) }
        // The erased position row leaves the continue join entirely (the real
        // repository's observation maps from the position table).
        continueItems.update { items ->
            items.filterNot { it.book.id == bookId && it.book.source == source }
        }
    }

    override fun observeTrashed(): Flow<List<PlaybackPosition>> =
        positionsState.map { it.values.filter { p -> p.removedAt != null }.toList() }

    override fun observeTrashedContinue(): Flow<List<ContinueItem>> =
        kotlinx.coroutines.flow.combine(positionsState, continueItems) { positions, items ->
            val trashed = positions.values.filter { it.removedAt != null }
                .map { "${it.bookSource.name}:${it.bookId}" }.toSet()
            items.filter { trashed.contains("${it.book.source.name}:${it.book.id}") }
        }

    override suspend fun getMostRecentActivePosition(): PlaybackPosition? =
        positionsState.value.values.filter { it.removedAt == null }.maxByOrNull { it.updatedAt }

    /** No-op in the fake: the stamp never feeds a UI assertion. */
    override suspend fun touchLastPlayed(bookId: String, source: BookSource) {
        touchCalls.add("$source:$bookId")
    }

    val touchCalls = mutableListOf<String>()
}

class FakeDownloadRepository : DownloadRepository {
    val downloads = MutableStateFlow<List<DownloadedBook>>(emptyList())
    val stats = MutableStateFlow(CacheStats(usedBytes = 0, limitBytes = AppSettings.DEFAULT_CACHE_LIMIT_BYTES, bookCount = 0))
    val cancelledBooks = mutableListOf<String>()
    val deletedBooks = mutableListOf<String>()
    val pinnedBooks = mutableSetOf<String>()

    /** F4.3: live work states the E2E drives directly. */
    val workStates = MutableStateFlow<List<DownloadWorkUi>>(emptyList())

    /** F4.3: units the Retry affordance re-enqueued, "SOURCE:bookId:unitKey". */
    val retriedUnits = mutableListOf<String>()

    /** F4.3: the chain shape each retry carried (minor 2), aligned with [retriedUnits]. */
    val retriedChains = mutableListOf<Boolean>()

    val copyAfterCalls = mutableListOf<Pair<String, Boolean>>()

    override suspend fun downloadBook(bookId: String, source: BookSource, chapters: List<Chapter>, copyAfter: Boolean) {
        copyAfterCalls.add(bookId to copyAfter) /* no-op otherwise in tests */
    }

    override suspend fun downloadChapter(chapter: Chapter) { /* no-op in tests */ }

    override fun getDownloadedBooks(): Flow<List<DownloadedBook>> = downloads

    override fun observeActiveDownloadWork(): Flow<List<DownloadWorkUi>> = workStates

    override suspend fun retryUnit(bookId: String, source: BookSource, unitKey: String, chain: Boolean) {
        retriedUnits.add("$source:$bookId:$unitKey")
        retriedChains.add(chain)
    }

    override suspend fun cancelBook(bookId: String, source: BookSource) {
        cancelledBooks.add(bookId)
    }

    override suspend fun deleteDownload(bookId: String, source: BookSource) {
        deletedBooks.add("$source:$bookId")
    }

    override suspend fun setPinned(bookId: String, source: BookSource, pinned: Boolean) {
        if (pinned) pinnedBooks.add("$source:$bookId") else pinnedBooks.remove("$source:$bookId")
    }

    override suspend fun enforceCacheLimit(triggerBookId: String?, triggerSource: BookSource?) { /* no-op in tests */ }

    override fun getCacheStats(): Flow<CacheStats> = stats
}

class FakeSettingsRepository : SettingsRepository {
    val state = MutableStateFlow(AppSettings())
    var lastDigestAt: Long? = null

    init {
        // Diagnosis trace (v0.8.2 debug round): every settings change logs
        // the discovery-relevant fields with a stack hint, so an unexpected
        // toggle-off in an instrumented run names its writer.
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined).launch {
            state.collect { s ->
                android.util.Log.i(
                    "SETTINGS_TRACE",
                    "includeExternal=${s.includeExternalInRecommendations} " +
                        "searchExternal=${s.searchExternalServices} " +
                        "storefront=${s.discoveryStorefront} " +
                        "writer=${Exception().stackTrace.drop(3).take(4).joinToString("<-") { e -> "${e.className.substringAfterLast('.')}.${e.methodName}" }}",
                )
            }
        }
    }

    override val settings: Flow<AppSettings> = state

    override suspend fun setDiscoveryInterestGenreIds(ids: List<String>) {
        state.update { it.copy(discoveryInterestGenreIds = ids) }
    }

    override suspend fun saveDiscoveryInterests(ids: List<String>, favourites: List<org.readaloud.app.domain.model.DiscoveryFavourite>) {
        state.value = state.value.copy(
            discoveryInterestGenreIds = ids, discoveryFavourites = favourites, discoveryInterestSetupDone = true,
        )
    }

    override suspend fun setDiscoveryInterestSetupDone(done: Boolean) {
        state.update { it.copy(discoveryInterestSetupDone = done) }
    }

    override suspend fun setIncludeExternalInRecommendations(enabled: Boolean) {
        state.update { it.copy(includeExternalInRecommendations = enabled) }
    }

    override suspend fun setSearchProvider(provider: org.readaloud.app.domain.model.ExternalProviderId, enabled: Boolean) {
        state.update { it.copy(searchProviders = if (enabled) it.searchProviders + provider else it.searchProviders - provider) }
    }

    override suspend fun setSearchExternalServices(enabled: Boolean) {
        state.update { it.copy(searchExternalServices = enabled) }
    }

    override suspend fun setExternalSearchDisclosureSeen(seen: Boolean) {
        state.update { it.copy(externalSearchDisclosureSeen = seen) }
    }

    override suspend fun setDiscoveryStorefront(storefront: String) {
        state.update { it.copy(discoveryStorefront = storefront) }
    }

    override suspend fun setEnabledSources(sources: List<String>) {
        state.update { it.copy(enabledSources = sources) }
    }

    override suspend fun setYoutubeCopyToServerEnabled(enabled: Boolean) {
        state.update { it.copy(youtubeCopyToServerEnabled = enabled) }
    }

    override suspend fun setSourceEnabled(sourceName: String, enabled: Boolean) {
        state.update { settings ->
            // Mirror the real repository (M29): the toggle modifies the
            // EFFECTIVE source list and carries the collapse rule; everything
            // else - including the final provider switched off - persists
            // EXPLICIT (D02 policy).
            val current = org.readaloud.app.domain.model.DiscoveryScope
                .selectedSourceNames(settings).toMutableList()
            if (enabled) {
                if (sourceName !in current) current.add(sourceName)
            } else {
                current.remove(sourceName)
            }
            val collapsesToDefault =
                current.toSet() == org.readaloud.app.domain.model.DiscoveryScope
                    .defaultEnabledNames(settings) &&
                    current.none { it in org.readaloud.app.domain.model.DiscoveryScope.optInNames }
            if (collapsesToDefault) {
                settings.copy(
                    enabledSources = emptyList(),
                    discoverySourceMode = org.readaloud.app.domain.model.DiscoverySourceMode.DEFAULT,
                )
            } else {
                settings.copy(
                    enabledSources = current,
                    discoverySourceMode = org.readaloud.app.domain.model.DiscoverySourceMode.EXPLICIT,
                )
            }
        }
    }

    override suspend fun addSkippedSeriesId(id: String) {
        state.update { if (id !in it.skippedSeriesIds) it.copy(skippedSeriesIds = it.skippedSeriesIds + id) else it }
    }

    override suspend fun removeSkippedSeriesId(id: String) {
        state.update { it.copy(skippedSeriesIds = it.skippedSeriesIds - id) }
    }

    override suspend fun addPreferredLanguage(tag: String) {
        state.update { if (tag !in it.preferredLanguages) it.copy(preferredLanguages = it.preferredLanguages + tag) else it }
    }

    override suspend fun removePreferredLanguage(tag: String) {
        state.update { it.copy(preferredLanguages = it.preferredLanguages - tag) }
    }

    override suspend fun clearPreferredLanguages() {
        state.update { it.copy(preferredLanguages = emptyList()) }
    }

    override suspend fun clearHiddenShelves() {
        state.update { it.copy(hiddenShelves = emptyList()) }
    }

    /** Shelf defaults in ONE edit (re-check MINOR-6): nothing hidden, no custom order. */
    override suspend fun restoreShelfDefaults() {
        state.update { it.copy(hiddenShelves = emptyList(), shelfOrder = emptyList()) }
    }

    override suspend fun setShelfHidden(typeName: String, visible: Boolean) {
        state.update { settings ->
            val hidden = settings.hiddenShelves.toMutableList()
            if (visible) hidden.remove(typeName) else if (typeName !in hidden) hidden.add(typeName)
            settings.copy(hiddenShelves = hidden)
        }
    }

    override suspend fun moveSourcePriority(category: ListeningCategory, source: BookSource?, by: Int) {
        state.update { it.copy(sourcePriority = it.sourcePriority.move(category, source, by)) }
    }

    override suspend fun moveShelf(typeName: String, up: Boolean) {
        state.update { settings ->
            val current = settings.shelfOrder
                .ifEmpty { org.readaloud.app.domain.model.DEFAULT_SHELF_ORDER.map { it.name } }
                .toMutableList()
            val index = current.indexOf(typeName)
            if (index < 0) return@update settings
            val target = if (up) index - 1 else index + 1
            if (target !in current.indices) return@update settings
            current.removeAt(index)
            current.add(target, typeName)
            settings.copy(shelfOrder = current)
        }
    }

    override suspend fun setUpdateTypeMuted(typeName: String, muted: Boolean) {
        state.update { settings ->
            val mutedList = settings.mutedUpdateTypes.toMutableList()
            if (muted) {
                if (typeName !in mutedList) mutedList.add(typeName)
            } else {
                mutedList.remove(typeName)
            }
            settings.copy(mutedUpdateTypes = mutedList)
        }
    }

    override suspend fun setBrowseSort(sort: org.readaloud.app.domain.model.BrowseSort) {
        state.update { it.copy(browseSort = sort) }
    }

    override suspend fun setPlaybackSpeed(speed: Float) {
        state.update { it.copy(playbackSpeed = speed) }
    }

    override suspend fun setSkipIntervalSeconds(seconds: Int) {
        state.update { it.copy(skipIntervalSeconds = seconds) }
    }

    override suspend fun setCacheLimitBytes(bytes: Long) {
        state.update { it.copy(cacheLimitBytes = bytes) }
    }

    override suspend fun setAutoCleanup(enabled: Boolean) {
        state.update { it.copy(autoCleanup = enabled) }
    }

    override suspend fun setAbsLibraryId(id: String) {
        state.update { it.copy(absLibraryId = id) }
    }

    override suspend fun setAbsFolderId(id: String) {
        state.update { it.copy(absFolderId = id) }
    }

    override suspend fun setAbsLibrarySelection(libraryId: String, folderId: String) {
        state.update { it.copy(absLibraryId = libraryId, absFolderId = folderId) }
    }

    override suspend fun clearAbsConnection() {
        state.update {
            it.copy(
                absUrl = "",
                absLibraryId = "",
                absFolderId = "",
                downloadDestination = org.readaloud.app.domain.model.DownloadDestination.ASK,
                rememberDownloadDestination = false,
            )
        }
    }

    override suspend fun setAbsWifiOnly(enabled: Boolean) {
        state.update { it.copy(absWifiOnly = enabled) }
    }

    override suspend fun setDownloadDestination(destination: org.readaloud.app.domain.model.DownloadDestination) {
        state.update { it.copy(downloadDestination = destination) }
    }

    override suspend fun setRememberDownloadDestination(remember: Boolean) {
        state.update { it.copy(rememberDownloadDestination = remember) }
    }

    override suspend fun setPreferredLanguages(languages: List<String>) {
        state.update { it.copy(preferredLanguages = languages) }
    }

    override suspend fun setNarrationPreference(preference: org.readaloud.app.domain.model.NarrationPreference) {
        state.update { it.copy(narrationPreference = preference) }
    }

    override suspend fun setSkippedSeriesIds(ids: List<String>) {
        state.update { it.copy(skippedSeriesIds = ids) }
    }

    override suspend fun addDismissedRecommendation(key: String) {
        state.update { if (key !in it.dismissedRecommendations) it.copy(dismissedRecommendations = it.dismissedRecommendations + key) else it }
    }

    override suspend fun removeDismissedRecommendation(key: String) {
        state.update { it.copy(dismissedRecommendations = it.dismissedRecommendations - key) }
    }

    override suspend fun setEnrichmentEnabled(enabled: Boolean) {
        state.update { it.copy(enrichmentEnabled = enabled) }
    }

    override suspend fun setExpansionDisclosureAccepted(accepted: Boolean) {
        state.update { it.copy(expansionDisclosureAccepted = accepted) }
    }

    override suspend fun setShelfOrder(types: List<String>) {
        state.update { it.copy(shelfOrder = types) }
    }

    override suspend fun setUpdateNotificationsEnabled(enabled: Boolean) {
        state.update { it.copy(updateNotificationsEnabled = enabled) }
    }

    override suspend fun setMutedUpdateTypes(types: List<String>) {
        state.update { it.copy(mutedUpdateTypes = types) }
    }

    override suspend fun setUpdateDigest(digest: org.readaloud.app.domain.model.UpdateDigest) {
        state.update { it.copy(updateDigest = digest) }
    }

    override suspend fun lastDigestAt(): Long? = lastDigestAt

    override suspend fun setLastDigestAt(epochMs: Long) {
        lastDigestAt = epochMs
    }
}

class FakeServerCopyRepository : org.readaloud.app.domain.repository.ServerCopyRepository {
    val copies = MutableStateFlow<List<org.readaloud.app.domain.model.ServerCopy>>(emptyList())

    override fun observeCopies(): Flow<List<org.readaloud.app.domain.model.ServerCopy>> = copies

    override suspend fun get(bookKey: String): org.readaloud.app.domain.model.ServerCopy? =
        copies.value.firstOrNull { it.bookKey == bookKey }

    override suspend fun upsert(copy: org.readaloud.app.domain.model.ServerCopy) {
        copies.update { current ->
            (current.filterNot { it.bookKey == copy.bookKey } + copy).sortedBy { it.bookKey }
        }
    }

    override suspend fun delete(bookKey: String) {
        copies.update { it.filterNot { c -> c.bookKey == bookKey } }
    }

    override suspend fun deleteUnlessMarked(bookKey: String): Boolean {
        var deleted = false
        copies.update { current ->
            val existing = current.firstOrNull { it.bookKey == bookKey }
            if (existing == null ||
                (existing.status != org.readaloud.app.domain.model.CopyStatus.UPLOAD_SENT &&
                    existing.status != org.readaloud.app.domain.model.CopyStatus.FAILED_PENDING_SCAN)
            ) {
                deleted = existing != null
                current.filterNot { c -> c.bookKey == bookKey }
            } else {
                current
            }
        }
        return deleted
    }

    override suspend fun markCopyingUnlessSent(
        copy: org.readaloud.app.domain.model.ServerCopy,
    ): Boolean {
        // The same marker rule as the Room implementation: UPLOAD_SENT and
        // FAILED_PENDING_SCAN keep their status (the test graph has no SQL,
        // so the check-then-write runs on the StateFlow's atomic update).
        var marked = false
        copies.update { current ->
            val existing = current.firstOrNull { it.bookKey == copy.bookKey }
            if (existing?.status == org.readaloud.app.domain.model.CopyStatus.UPLOAD_SENT ||
                existing?.status == org.readaloud.app.domain.model.CopyStatus.FAILED_PENDING_SCAN
            ) {
                current
            } else {
                marked = true
                (current.filterNot { it.bookKey == copy.bookKey } +
                    copy.copy(status = org.readaloud.app.domain.model.CopyStatus.COPYING))
                    .sortedBy { it.bookKey }
            }
        }
        return marked
    }

    override suspend fun upsertFailureUnlessMarked(
        copy: org.readaloud.app.domain.model.ServerCopy,
    ) {
        // Mirrors ServerCopyDao.upsertFailureUnlessMarked atomically on the
        // StateFlow: insert when absent; on an unmarked row update ONLY status
        // (preserving itemId/copiedAt/metadata); UPLOAD_SENT and
        // FAILED_PENDING_SCAN rows stay completely untouched (poll-only).
        copies.update { current ->
            val existing = current.firstOrNull { it.bookKey == copy.bookKey }
            when {
                existing == null ->
                    (current + copy).sortedBy { it.bookKey }
                existing.status == org.readaloud.app.domain.model.CopyStatus.UPLOAD_SENT ||
                    existing.status == org.readaloud.app.domain.model.CopyStatus.FAILED_PENDING_SCAN ->
                    current
                else ->
                    (current.filterNot { it.bookKey == copy.bookKey } +
                        existing.copy(status = copy.status)).sortedBy { it.bookKey }
            }
        }
    }

    fun resetAll() {
        copies.value = emptyList()
    }
}

class FakeFollowRepository : org.readaloud.app.domain.repository.FollowRepository {
    val follows = MutableStateFlow<List<org.readaloud.app.domain.model.Follow>>(emptyList())

    override fun observeFollows(): Flow<List<org.readaloud.app.domain.model.Follow>> = follows

    override fun observeFollows(type: org.readaloud.app.domain.model.FollowEntityType):
        Flow<List<org.readaloud.app.domain.model.Follow>> =
        follows.map { list -> list.filter { it.type == type } }

    override suspend fun isFollowing(
        type: org.readaloud.app.domain.model.FollowEntityType,
        source: BookSource,
        externalId: String,
    ): Boolean = follows.value.any { it.type == type && it.source == source && it.externalId == externalId }

    override suspend fun follow(
        type: org.readaloud.app.domain.model.FollowEntityType,
        source: BookSource,
        externalId: String,
        displayName: String,
    ) {
        // Provider-scoped identity: re-following the same entity updates in
        // place, preserving any persisted cross-provider partner (K3).
        follows.update { current ->
            val existing = current.firstOrNull { it.type == type && it.source == source && it.externalId == externalId }
            val entry = org.readaloud.app.domain.model.Follow(
                id = "${type.name}:${source.name}:$externalId",
                type = type,
                source = source,
                externalId = externalId,
                displayName = displayName,
                followedAt = System.currentTimeMillis(),
                partner = existing?.partner,
            )
            if (existing == null) current + entry
            else current.map { if (it.id == entry.id) entry else it }
        }
    }

    override suspend fun unfollow(
        type: org.readaloud.app.domain.model.FollowEntityType,
        source: BookSource,
        externalId: String,
    ) {
        follows.update { current ->
            current.filterNot { it.type == type && it.source == source && it.externalId == externalId }
        }
    }

    override suspend fun setPartner(
        type: org.readaloud.app.domain.model.FollowEntityType,
        source: BookSource,
        externalId: String,
        partner: org.readaloud.app.domain.model.SeriesPartner?,
    ) {
        follows.update { current ->
            current.map {
                if (it.type == type && it.source == source && it.externalId == externalId) {
                    it.copy(partner = partner)
                } else {
                    it
                }
            }
        }
    }

    fun resetAll() {
        follows.value = emptyList()
    }
}

/**
 * Entity search fake: supports the server source by default (the only source
 * with entity search today) and delegates to a real repository built against
 * MockWebServer when a test wires one in.
 */
class FakeEntitySearchRepository : org.readaloud.app.domain.repository.EntitySearchRepository {
    var delegate: org.readaloud.app.domain.repository.EntitySearchRepository? = null
    // KNIGAVUHE joins the supported set: the real registry declares it since
    // K2 (card-derived refs); tests that wire the handler exercise the real
    // path, and the series lane/detail gates read supports().
    var supportedSources: Set<BookSource> = setOf(BookSource.ABS_SERVER, BookSource.KNIGAVUHE)

    /**
     * Knigavuhe slot (K2): tests wire the REAL handler (over MockWebServer
     * fixtures) so the card-derived refs and listing pages run end to end.
     */
    var knigavuheHandler: org.readaloud.app.data.repository.KnigavuheEntityHandler? = null

    /**
     * Series-listing slot (K3): tests serve merged cross-provider series
     * books per target (own + partner listings) without network.
     */
    var seriesBooks: ((org.readaloud.app.domain.model.EntityRefTarget) -> List<Book>)? = null

    override fun supports(source: BookSource): Boolean {
        // supportedSources governs (it includes KNIGAVUHE since K2, matching
        // the real registry); a wired handler only changes what search and
        // booksFor return, not whether the source is supported.
        return delegate?.supports(source) ?: (source in supportedSources)
    }

    override suspend fun search(
        query: String,
        source: BookSource,
    ): org.readaloud.app.domain.model.EntitySearchResults {
        if (source == BookSource.KNIGAVUHE) {
            return knigavuheHandler?.search(query)
                ?: org.readaloud.app.domain.model.EntitySearchResults()
        }
        return delegate?.search(query, source) ?: org.readaloud.app.domain.model.EntitySearchResults()
    }

    override suspend fun booksFor(
        target: org.readaloud.app.domain.model.EntityRefTarget,
    ): org.readaloud.app.domain.model.EntityBooksPage {
        if (target.source == BookSource.KNIGAVUHE && knigavuheHandler != null) {
            return knigavuheHandler!!.booksFor(target)
        }
        seriesBooks?.let { return org.readaloud.app.domain.model.EntityBooksPage(books = it(target)) }
        return delegate?.booksFor(target)
            ?: org.readaloud.app.domain.model.EntityBooksPage()
    }

    override suspend fun booksFor(
        target: org.readaloud.app.domain.model.EntityRefTarget,
        page: Int,
    ): org.readaloud.app.domain.model.EntityBooksPage = requireNotNull(delegate).booksFor(target, page)

    override suspend fun genreSuggestions(source: BookSource): List<String> =
        delegate?.genreSuggestions(source)
            ?: when (source) {
                BookSource.LIBRIVOX ->
                    org.readaloud.app.domain.model.CatalogGenres.LIBRIVOX_VERIFIED
                BookSource.AKNINGA ->
                    org.readaloud.app.domain.model.CatalogGenres.AKNINGA_SECTIONS.map { it.first }
                // Knigavuhe static vocabulary (K2): slug tokens.
                BookSource.KNIGAVUHE ->
                    org.readaloud.app.domain.model.CatalogGenres.KNIGAVUHE_GENRES.map { it.first }
                else -> emptyList()
            }

    fun resetAll() {
        delegate = null
        knigavuheHandler = null
        seriesBooks = null
        supportedSources = setOf(BookSource.ABS_SERVER, BookSource.KNIGAVUHE)
    }
}

class FakeSavedSearchRepository : org.readaloud.app.domain.repository.SavedSearchRepository {
    val searches = MutableStateFlow<List<org.readaloud.app.domain.model.SavedSearch>>(emptyList())
    private var idCounter = 0

    override fun observeSavedSearches(): Flow<List<org.readaloud.app.domain.model.SavedSearch>> = searches

    override fun observePinned(): Flow<List<org.readaloud.app.domain.model.SavedSearch>> =
        searches.map { list -> list.filter { it.pinnedToHome } }

    override suspend fun get(id: String): org.readaloud.app.domain.model.SavedSearch? =
        searches.value.firstOrNull { it.id == id }

    override suspend fun save(
        name: String,
        query: org.readaloud.app.domain.model.SavedSearchQuery,
    ): org.readaloud.app.domain.model.SavedSearch {
        val saved = org.readaloud.app.domain.model.SavedSearch(
            id = "saved-${++idCounter}",
            name = name,
            query = query,
            pinnedToHome = false,
            createdAt = System.currentTimeMillis(),
        )
        searches.update { it + saved }
        return saved
    }

    override suspend fun update(saved: org.readaloud.app.domain.model.SavedSearch) {
        searches.update { current -> current.map { if (it.id == saved.id) saved else it } }
    }

    override suspend fun delete(id: String) {
        searches.update { it.filterNot { s -> s.id == id } }
    }

    override suspend fun setPinned(id: String, pinned: Boolean) {
        searches.update { current -> current.map { if (it.id == id) it.copy(pinnedToHome = pinned) else it } }
    }

    fun resetAll() {
        searches.value = emptyList()
        idCounter = 0
    }
}

class FakeUpdateRepository : org.readaloud.app.domain.repository.UpdateRepository {
    val events = MutableStateFlow<List<org.readaloud.app.domain.model.UpdateEvent>>(emptyList())

    override fun observeEvents(): Flow<List<org.readaloud.app.domain.model.UpdateEvent>> =
        events.map { list -> list.filterNot { it.dismissed } }

    override fun observeUnseenCount(): Flow<Int> =
        events.map { list -> list.count { !it.seen && !it.dismissed } }

    override suspend fun get(id: String): org.readaloud.app.domain.model.UpdateEvent? =
        events.value.firstOrNull { it.id == id }

    override suspend fun recordIfAbsent(
        event: org.readaloud.app.domain.model.UpdateEvent,
    ): Boolean {
        if (events.value.any { it.id == event.id }) return false
        events.update { it + event }
        return true
    }

    override suspend fun markSeen(id: String) {
        events.update { list -> list.map { if (it.id == id) it.copy(seen = true) else it } }
    }

    override suspend fun markAllSeen() {
        events.update { list -> list.map { it.copy(seen = true) } }
    }

    override suspend fun dismiss(id: String) {
        events.update { list -> list.map { if (it.id == id) it.copy(dismissed = true) else it } }
    }

    fun resetAll() {
        events.value = emptyList()
    }
}

class FakeEnrichmentRepository : org.readaloud.app.domain.repository.EnrichmentRepository {
    val records = MutableStateFlow<Map<String, org.readaloud.app.domain.model.EnrichmentRecord>>(emptyMap())
    val lookupCalls = mutableListOf<String>()

    /** Every key read through [observeFor]: the alternate-recording filter on the detail screen. */
    val observeForCalls = mutableListOf<String>()

    override fun observeFor(bookKey: String): Flow<org.readaloud.app.domain.model.EnrichmentRecord?> {
        observeForCalls.add(bookKey)
        return records.map { it[bookKey] }
    }

    override suspend fun lookup(
        book: Book,
    ): org.readaloud.app.domain.model.EnrichmentRecord? {
        val bookKey = "${book.source.name}:${book.id}"
        lookupCalls.add(bookKey)
        return records.value[bookKey]
    }

    fun seed(record: org.readaloud.app.domain.model.EnrichmentRecord) {
        records.update { it + (record.bookKey to record) }
    }

    fun resetAll() {
        records.value = emptyMap()
        lookupCalls.clear()
        observeForCalls.clear()
    }
}

/**
 * Fake expanded discovery (unified catalogue U5): the test drives the
 * metadata-only works, the failure state and the personal-scope block
 * directly; [calls] records the consent flag each expansion ran with.
 */
class FakeExpandedDiscoveryRepository :
    org.readaloud.app.domain.repository.ExpandedDiscoveryRepository {

    var works: List<org.readaloud.app.domain.model.MetadataWork> = emptyList()
    var failed: Boolean = false
    var scopeBlocked: Boolean = false
    var throwOnCall: Exception? = null
    val calls = mutableListOf<Triple<
        org.readaloud.app.domain.model.DiscoveryQuery,
        org.readaloud.app.domain.model.DiscoveryResults,
        Boolean,
    >>()

    fun resetAll() {
        works = emptyList()
        failed = false
        scopeBlocked = false
        throwOnCall = null
        calls.clear()
    }

    override suspend fun expand(
        query: org.readaloud.app.domain.model.DiscoveryQuery,
        available: org.readaloud.app.domain.model.DiscoveryResults,
        confirmedPrivateScope: Boolean,
    ): org.readaloud.app.domain.model.ExpandedDiscoveryResults {
        calls.add(Triple(query, available, confirmedPrivateScope))
        throwOnCall?.let { throw it }
        return org.readaloud.app.domain.model.ExpandedDiscoveryResults(
            works = works,
            failed = failed,
            scopeBlocked = scopeBlocked,
        )
    }
}

/** Fake tracked-work store (unified catalogue U6): in-memory, observable. */
class FakeTrackedWorkRepository :
    org.readaloud.app.domain.repository.TrackedWorkRepository {

    private val works =
        kotlinx.coroutines.flow.MutableStateFlow<List<org.readaloud.app.domain.model.TrackedWork>>(
            emptyList(),
        )

    override fun observeAll():
        Flow<List<org.readaloud.app.domain.model.TrackedWork>> = works

    override suspend fun get(
        workKey: String,
    ): org.readaloud.app.domain.model.TrackedWork? =
        works.value.firstOrNull { it.workKey == workKey }

    /**
     * Mirrors the Room rotation query (F8.7/M43; review round): least
     * recently ATTEMPTED first, NULL `lastAttemptedAt` first, then oldest
     * track.
     */
    override suspend fun nextForRecheck(
        limit: Int,
    ): List<org.readaloud.app.domain.model.TrackedWork> =
        works.value.sortedWith(
            compareBy({ it.lastAttemptedAt ?: Long.MIN_VALUE }, { it.trackedAt }),
        ).take(limit)

    override suspend fun track(work: org.readaloud.app.domain.model.TrackedWork) {
        works.update { current ->
            (current.filterNot { it.workKey == work.workKey } + work)
                .sortedByDescending { it.trackedAt }
        }
    }

    override suspend fun untrack(workKey: String) {
        works.update { it.filterNot { w -> w.workKey == workKey } }
    }

    override suspend fun recordCheck(workKey: String, checkedAt: Long) {
        works.update { current ->
            current.map {
                if (it.workKey == workKey) it.copy(lastCheckedAt = checkedAt) else it
            }
        }
    }

    override suspend fun recordAttempt(workKey: String, attemptedAt: Long) {
        works.update { current ->
            current.map {
                if (it.workKey == workKey) it.copy(lastAttemptedAt = attemptedAt) else it
            }
        }
    }

    fun resetAll() {
        works.value = emptyList()
    }
}

/**
 * The notification-permission seam (F8.1 review): the test graph binds
 * [org.readaloud.app.data.notifications.NotificationPermission] to ONE
 * pinned instance of this class, so a test flips the digest delivery's
 * permission decision directly instead of revoking the device's runtime
 * permission (which kills the app process - and the instrumentation inside
 * it). Default true, like a freshly granted install.
 */
class FakeNotificationPermission :
    org.readaloud.app.data.notifications.NotificationPermission {

    /** What [canPost] answers; tests set it for the deny path. */
    var allowed: Boolean = true

    override fun canPost(): Boolean = allowed

    fun reset() {
        allowed = true
    }
}
