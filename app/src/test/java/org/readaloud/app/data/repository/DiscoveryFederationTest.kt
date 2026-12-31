// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.data.remote.NetworkMonitor
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoveryQuery
import org.readaloud.app.domain.model.EntityPageKind
import org.readaloud.app.domain.model.EntityRef
import org.readaloud.app.domain.model.EntitySearchResults
import org.readaloud.app.domain.model.NarrationType
import org.readaloud.app.domain.model.SearchQuery
import org.readaloud.app.domain.model.SourceStatus
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.domain.repository.EntitySearchRepository
import org.readaloud.app.data.local.prefs.SettingsRepositoryImpl
import org.readaloud.app.testing.StubPlaybackRepository

/**
 * Unified catalogue federation rules (UNIFIED_DISCOVER_DESIGN.md 7), tested
 * without a UI: deterministic merge order, dedupe, scope explanation, genre
 * routing honesty and entity fan-out.
 */
class DiscoveryFederationTest {

    // --- stubs ---

    private class StubBookRepository : BookRepository {
        val searchCalls = mutableListOf<SearchQuery>()
        val startedSearches = mutableListOf<SearchQuery>()
        val browseCalls = mutableListOf<BookSource>()
        var searchResults: Map<BookSource, List<Book>> = emptyMap()
        var browseResults: Map<BookSource, List<Book>> = emptyMap()
        var throwOnSources: Set<BookSource> = emptySet()
        /** Sources whose page reports fullPage (load-more honesty tests). */
        var fullPageSources: Set<BookSource> = emptySet()
        /** F5 review fix 8: sources whose page reports itself partial. */
        var partialSources: Set<BookSource> = emptySet()
        /** F5 review fix 11: sources whose fetch throws the offline error. */
        var offlineSources: Set<BookSource> = emptySet()
        /** Review round 2, major 3: sources whose fetch throws the rate-limit error. */
        var rateLimitedSources: Set<BookSource> = emptySet()
        /** F5 review fix 16: sources whose BROWSE page reports a cache hit. */
        var fromCacheSources: Set<BookSource> = emptySet()
        /** Review round 2, major 4: the language override each browse call received. */
        val browseOverrides = mutableMapOf<BookSource, List<String>?>()

        private val searchCallIndex = mutableMapOf<BookSource, Int>()
        /** Review round 2, major 5: scripted per-source pages consumed in call order. */
        var searchScript: Map<BookSource, List<org.readaloud.app.domain.model.SourcePage>> = emptyMap()
        /** Review: sources whose search suspends forever (drives TIMED_OUT). */
        var hangSources: Set<BookSource> = emptySet()
        /** Review A7: per-source virtual delay (ms) before the answer. */
        var delaySources: Map<BookSource, Long> = emptyMap()

        override suspend fun search(query: SearchQuery): org.readaloud.app.domain.model.SourcePage {
            startedSearches.add(query)
            delaySources[query.source]?.let { kotlinx.coroutines.delay(it) }
            if (query.source in throwOnSources) throw java.io.IOException("boom")
            if (query.source in offlineSources) throw org.readaloud.app.domain.model.OfflineException()
            if (query.source in rateLimitedSources) {
                throw org.readaloud.app.data.remote.RateLimitException(retryAfterSeconds = 12)
            }
            if (query.source in hangSources) {
                awaitCancellation()
            }
            val script = searchScript[query.source]
            searchCalls.add(query)
            if (script != null) {
                val index = searchCallIndex.getOrDefault(query.source, 0)
                searchCallIndex[query.source] = index + 1
                return script[index]
            }
            val books = searchResults[query.source] ?: emptyList()
            return org.readaloud.app.domain.model.SourcePage(
                books = books,
                fullPage = query.source in fullPageSources,
                partial = query.source in partialSources,
                fromCache = query.source in fromCacheSources,
            )
        }

        override suspend fun getBookDetails(bookId: String, source: BookSource): BookDetails =
            throw UnsupportedOperationException()

        override suspend fun getNewReleases(
            source: BookSource,
            page: Int,
            languageOverride: List<String>?,
        ): org.readaloud.app.domain.model.SourcePage {
            if (source in throwOnSources) throw java.io.IOException("boom")
            if (source in offlineSources) throw org.readaloud.app.domain.model.OfflineException()
            browseCalls.add(source)
            browseOverrides[source] = languageOverride
            val books = browseResults[source] ?: emptyList()
            return org.readaloud.app.domain.model.SourcePage(
                books = books,
                fullPage = source in fullPageSources,
                fromCache = source in fromCacheSources,
            )
        }

        override fun getBookmarks(): Flow<List<Book>> = flowOf(emptyList())
        override suspend fun setBookmarked(book: Book, bookmarked: Boolean) {}
        override suspend fun getCachedBook(bookId: String, source: BookSource): Book? = null
        override suspend fun getCachedDetails(bookId: String, source: BookSource): BookDetails? = null
    }

    private class StubEntityRepository : EntitySearchRepository {
        var supported: Set<BookSource> = emptySet()
        var results: EntitySearchResults = EntitySearchResults()
        var vocabulary: Map<BookSource, List<String>> = emptyMap()

        override fun supports(source: BookSource): Boolean = source in supported
        override suspend fun search(query: String, source: BookSource): EntitySearchResults = results
        override suspend fun booksFor(target: org.readaloud.app.domain.model.EntityRefTarget): org.readaloud.app.domain.model.EntityBooksPage =
            org.readaloud.app.domain.model.EntityBooksPage()

        override suspend fun genreSuggestions(source: BookSource): List<String> =
            vocabulary[source] ?: emptyList()
    }

    private val onlineMonitor = object : NetworkMonitor {
        override val isOnline = flowOf(true)
        override val isOnWifiFlow = kotlinx.coroutines.flow.flowOf(true)
        override fun isCurrentlyOnline(): Boolean = true
        override fun isOnWifi(): Boolean = true
    }

    private fun newRepo(
        books: StubBookRepository = StubBookRepository(),
        entities: StubEntityRepository = StubEntityRepository(),
        settings: AppSettings = AppSettings(),
        playback: StubPlaybackRepository = StubPlaybackRepository(),
    ): Pair<UnifiedDiscoveryRepository, StubBookRepository> {
        val unified = UnifiedDiscoveryRepository(
            books, entities, SettingsRepositoryImpl(newDataStore(settings)),
            onlineMonitor, playback,
        )
        return unified to books
    }

    /** The entity stub too, for tests that route through genre vocabulary. */
    private fun newRepoWithEntities(
        books: StubBookRepository = StubBookRepository(),
        entities: StubEntityRepository = StubEntityRepository(),
        settings: AppSettings = AppSettings(),
        playback: StubPlaybackRepository = StubPlaybackRepository(),
    ): Triple<UnifiedDiscoveryRepository, StubBookRepository, StubEntityRepository> {
        val unified = UnifiedDiscoveryRepository(
            books, entities, SettingsRepositoryImpl(newDataStore(settings)),
            onlineMonitor, playback,
        )
        return Triple(unified, books, entities)
    }

    private fun newDataStore(settings: AppSettings):
        androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences> {
        val state = MutableStateFlow(buildInitial(settings))
        return object : androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences> {
            override val data: Flow<androidx.datastore.preferences.core.Preferences> = state
            override suspend fun updateData(
                block: suspend (androidx.datastore.preferences.core.Preferences) -> androidx.datastore.preferences.core.Preferences,
            ): androidx.datastore.preferences.core.Preferences {
                val next = block(state.value)
                state.value = next
                return next
            }
        }
    }

    private fun buildInitial(settings: AppSettings): androidx.datastore.preferences.core.Preferences {
        // Only the fields the federation consults matter here.
        val prefs = androidx.datastore.preferences.core.mutablePreferencesOf(
            androidx.datastore.preferences.core.stringPreferencesKey("abs_url") to settings.absUrl,
            androidx.datastore.preferences.core.stringPreferencesKey("abs_user") to settings.absUsername,
            androidx.datastore.preferences.core.stringPreferencesKey("enabled_sources") to
                settings.enabledSources.joinToString(","),
            androidx.datastore.preferences.core.stringPreferencesKey("preferred_languages") to
                settings.preferredLanguages.joinToString(","),
        )
        if (settings.discoverySourceMode != org.readaloud.app.domain.model.DiscoverySourceMode.DEFAULT) {
            prefs[androidx.datastore.preferences.core.stringPreferencesKey("discovery_source_mode")] =
                settings.discoverySourceMode.name
        }
        return prefs
    }

    private fun book(id: String, source: BookSource, workKey: String? = null) = Book(
        id = id, source = source, title = "Title $id", author = "Author", workKey = workKey,
    )

    // --- tests ---

    @Test
    fun disablingAProviderWhileItWaitsForAnAvailabilitySlotPreventsTheRequest() = runTest {
        val books = StubBookRepository().apply {
            delaySources = BookSource.entries.associateWith { 1_000L }
        }
        val settings = SettingsRepositoryImpl(newDataStore(AppSettings()))
        val discovery = UnifiedDiscoveryRepository(
            books, StubEntityRepository(), settings, onlineMonitor, StubPlaybackRepository(),
        )
        val result = async { discovery.findAvailability(DiscoveryQuery(text = "title")) }
        testScheduler.runCurrent()
        val queued = BookSource.INTERNET_ARCHIVE
        assertEquals(2, books.startedSearches.size)
        assertTrue(books.startedSearches.none { it.source == queued })

        settings.setSourceEnabled(queued.name, false)

        assertEquals(2, result.await().searched.size)
        assertTrue(books.startedSearches.none { it.source == queued })
    }

    @Test
    fun availabilityLookupsShareTwoSlotsAcrossBooks() = runTest {
        val (discovery, books) = newRepo()
        books.delaySources = BookSource.entries.associateWith { 1_000L }
        val first = async { discovery.findAvailability(DiscoveryQuery(text = "first")) }
        val second = async { discovery.findAvailability(DiscoveryQuery(text = "second")) }

        testScheduler.runCurrent()
        assertEquals(2, books.startedSearches.size)
        testScheduler.advanceTimeBy(1_000)
        testScheduler.runCurrent()
        assertEquals(4, books.startedSearches.size)

        assertEquals(3, first.await().searched.size)
        assertEquals(3, second.await().searched.size)
    }

    @Test
    fun offlineSourceIsReportedOfflineNotFailed() = runTest {
        // F5 review fix 11: OfflineException maps to SourceStatus.OFFLINE -
        // the coverage banner names the real reason.
        val (discovery, books) = newRepo()
        books.searchResults = mapOf(BookSource.LIBRIVOX to listOf(book("a", BookSource.LIBRIVOX)))
        books.offlineSources = setOf(BookSource.INTERNET_ARCHIVE)
        val results = discovery.search(DiscoveryQuery(text = "t"))
        val ia = results.outcomes.first { it.source == BookSource.INTERNET_ARCHIVE }
        assertEquals(SourceStatus.OFFLINE, ia.status)
        val lv = results.outcomes.first { it.source == BookSource.LIBRIVOX }
        assertEquals(SourceStatus.OK, lv.status)
        assertEquals(listOf("a"), results.books.map { it.id })
    }

    @Test
    fun partialPageIsAnOkOutcomeThatSaysSo() = runTest {
        // F5 review fix 8: a source's PARTIAL page keeps its books on screen
        // and reports the gap - OK with detail "partial", plus the results'
        // partialPages flag for the coverage note.
        val (discovery, books) = newRepo()
        books.searchResults = mapOf(BookSource.LIBRIVOX to listOf(book("a", BookSource.LIBRIVOX)))
        books.partialSources = setOf(BookSource.LIBRIVOX)
        val results = discovery.search(DiscoveryQuery(text = "t"))
        val lv = results.outcomes.first { it.source == BookSource.LIBRIVOX }
        assertEquals(SourceStatus.OK, lv.status)
        assertEquals("partial", lv.detail)
        assertTrue(results.partialPages)
        assertEquals(listOf("a"), results.books.map { it.id })
    }

    // --- Review round 2: majors 3 and 5, items 8 and 16 ---

    @Test
    fun aRateLimitedSourceGetsItsOwnOutcome() = runTest {
        // Major 3: the typed rate-limit error is a per-source outcome the UI
        // names with the dedicated string - not a generic FAILED.
        val (discovery, books) = newRepo()
        books.searchResults = mapOf(BookSource.LIBRIVOX to listOf(book("a", BookSource.LIBRIVOX)))
        books.rateLimitedSources = setOf(BookSource.INTERNET_ARCHIVE)
        val results = discovery.search(DiscoveryQuery(text = "t"))
        val ia = results.outcomes.first { it.source == BookSource.INTERNET_ARCHIVE }
        assertEquals(SourceStatus.RATE_LIMITED, ia.status)
        assertEquals("rate limited", ia.detail)
        assertTrue(results.books.isNotEmpty())
    }

    @Test
    fun loadMoreCarriesEachSourceOwnCursor() = runTest {
        // Review round 3, major 5 (F7.2): the CALLER carries per-source
        // cursors; a load-more hands each source the cursor its LAST page
        // returned (Knigavuhe's over-fetch consumes raw card pages) - never
        // query.page, which would re-read consumed pages.
        val (discovery, books) = newRepo(
            settings = AppSettings(enabledSources = listOf("KNIGAVUHE")),
        )
        books.searchScript = mapOf(
            BookSource.KNIGAVUHE to listOf(
                // Page 0: an over-fetched 30-book window (pageSize 20), the
                // cursor names raw source page 2.
                org.readaloud.app.domain.model.SourcePage(
                    books = (0 until 30).map { book("kv$it", BookSource.KNIGAVUHE) },
                    fullPage = true,
                    nextCursor = "2",
                ),
                // The continuation starts at the cursor and ends the index.
                org.readaloud.app.domain.model.SourcePage(
                    books = listOf(book("kv-next", BookSource.KNIGAVUHE)),
                    fullPage = false,
                    nextCursor = null,
                ),
            ),
        )
        val query = DiscoveryQuery(text = "t", sources = listOf(BookSource.KNIGAVUHE))
        val first = discovery.search(query)
        assertEquals(30, first.books.size)
        // The repository is STATELESS: page 0's continuation travels in the
        // results, and the caller passes it back.
        assertEquals(mapOf(BookSource.KNIGAVUHE to "2"), first.continuations)
        val second = discovery.search(query.copy(page = 1, cursors = first.continuations))
        val continuationCall = books.searchCalls.last()
        assertEquals(
            "load-more read the source's cursor (2), not query.page (1)",
            2,
            continuationCall.page,
        )
        // The exhausted continuation page reports the source as done.
        assertEquals(
            "an exhausted source carries the empty continuation",
            "",
            second.continuations[BookSource.KNIGAVUHE],
        )
        // A further load-more with the empty cursor skips the source entirely.
        discovery.search(query.copy(page = 2, cursors = second.continuations))
        assertEquals("the exhausted source is not fetched again", 2, books.searchCalls.size)
    }

    @Test
    fun aSourceMissingFromTheCursorsStartsAtItsPageZero() = runTest {
        // Review round 3, m4: a source that FAILED or TIMED OUT has no
        // continuation - the next load-more gives it its page 0 again
        // (it is retried from its start, never skipped to page 1).
        val (discovery, books) = newRepo(
            settings = AppSettings(enabledSources = listOf("KNIGAVUHE")),
        )
        books.searchScript = mapOf(
            BookSource.KNIGAVUHE to listOf(
                org.readaloud.app.domain.model.SourcePage(
                    books = listOf(book("kv1", BookSource.KNIGAVUHE)),
                    fullPage = true,
                    nextCursor = "7",
                ),
            ),
        )
        val query = DiscoveryQuery(text = "t", sources = listOf(BookSource.KNIGAVUHE))
        val first = discovery.search(query)
        assertEquals(0, books.searchCalls.last().page)
        assertEquals(
            "the source's own cursor continues it",
            "7",
            first.continuations[BookSource.KNIGAVUHE],
        )
        // The source's own continuation is honoured on load-more...
        discovery.search(query.copy(page = 1, cursors = first.continuations))
        assertEquals("the caller's cursor names the source page", 7, books.searchCalls.last().page)
        // ...while a source WITHOUT a recorded continuation (failed/timed out)
        // starts at its page 0 again.
        discovery.search(query.copy(page = 2, cursors = emptyMap()))
        assertEquals("absent cursor = page 0 again", 0, books.searchCalls.last().page)
    }

    @Test
    fun twoSourcesKeepTheirOwnCursorsAcrossLoadMore() = runTest {
        // Review round 3, major 5: per-source cursors travel PER SOURCE - one
        // source's cursor never becomes another's page.
        val (discovery, books) = newRepo(
            settings = AppSettings(enabledSources = listOf("KNIGAVUHE", "LIBRIVOX")),
        )
        books.searchScript = mapOf(
            BookSource.KNIGAVUHE to listOf(
                org.readaloud.app.domain.model.SourcePage(
                    books = listOf(book("kv1", BookSource.KNIGAVUHE)),
                    fullPage = true,
                    nextCursor = "5",
                ),
                org.readaloud.app.domain.model.SourcePage(
                    books = listOf(book("kv2", BookSource.KNIGAVUHE)),
                    fullPage = false,
                    nextCursor = null,
                ),
            ),
            BookSource.LIBRIVOX to listOf(
                org.readaloud.app.domain.model.SourcePage(
                    books = listOf(book("lv1", BookSource.LIBRIVOX)),
                    fullPage = true,
                    nextCursor = null, // page semantics: full but cursor-less
                ),
            ),
        )
        val query = DiscoveryQuery(
            text = "t",
            sources = listOf(BookSource.KNIGAVUHE, BookSource.LIBRIVOX),
        )
        val first = discovery.search(query)
        assertEquals(
            mapOf(BookSource.KNIGAVUHE to "5", BookSource.LIBRIVOX to "1"),
            first.continuations,
        )
        discovery.search(query.copy(page = 1, cursors = first.continuations))
        // The fan-out is parallel: compare per source, not per arrival order.
        val pagesBySource = books.searchCalls
            .groupBy({ it.source }, { it.page })
        assertEquals(setOf(0, 5), pagesBySource[BookSource.KNIGAVUHE]?.toSet())
        assertEquals(setOf(0, 1), pagesBySource[BookSource.LIBRIVOX]?.toSet())
    }

    @Test
    fun eachSourceRunsOnItsOwnBudgetWithVirtualTime() = runTest {
        // Review A7/B2: LibriVox answers at virtual 10s - INSIDE its
        // streaming budget - while IA (default 8s budget) times out at the
        // same moment. One global budget would have dropped LibriVox's
        // answer.
        val (discovery, books) = newRepo(
            settings = AppSettings(enabledSources = listOf("LIBRIVOX", "INTERNET_ARCHIVE")),
        )
        books.searchResults = mapOf(
            BookSource.LIBRIVOX to listOf(book("lv1", BookSource.LIBRIVOX)),
        )
        books.delaySources = mapOf(BookSource.LIBRIVOX to 10_000L)
        books.hangSources = setOf(BookSource.INTERNET_ARCHIVE)
        // searchStream (the Discover screen): LibriVox's 30s budget admits the
        // 10s answer; IA's default 8s budget times it out at the same moment.
        val results = discovery.searchStream(DiscoveryQuery(text = "t")).toList()
        assertEquals(
            SourceStatus.TIMED_OUT,
            results.last().outcomes.first { it.source == BookSource.INTERNET_ARCHIVE }.status,
        )
        assertEquals(
            SourceStatus.OK,
            results.last().outcomes.first { it.source == BookSource.LIBRIVOX }.status,
        )
        assertEquals(listOf("lv1"), results.last().books.map { it.id })
    }

    @Test
    fun searchStreamEmitsInCompletionOrderAndFinalEqualsSearch() = runTest {
        // B4: per-source snapshots in completion order (LIBRIVOX fast, IA
        // delayed via virtual time); the FINAL emission equals search().
        val (discovery, books) = newRepo(
            settings = AppSettings(enabledSources = listOf("LIBRIVOX", "INTERNET_ARCHIVE")),
        )
        books.searchResults = mapOf(
            BookSource.LIBRIVOX to listOf(book("lv1", BookSource.LIBRIVOX)),
            BookSource.INTERNET_ARCHIVE to listOf(book("ia1", BookSource.INTERNET_ARCHIVE)),
        )
        books.delaySources = mapOf(BookSource.INTERNET_ARCHIVE to 5_000L)
        // includeEntities off: the entity fan-out is not a stream participant
        // in this test (its snapshot would add a fourth emission).
        val query = DiscoveryQuery(text = "t", includeEntities = false)
        val emissions: List<org.readaloud.app.domain.model.DiscoveryResults> =
            discovery.searchStream(query).toList()
        assertEquals("one snapshot per completed source + final", 3, emissions.size)
        // Snapshot 1: LIBRIVOX only; IA still pending.
        assertEquals(listOf("lv1"), emissions[0].books.map { it.id })
        assertEquals(listOf(BookSource.INTERNET_ARCHIVE), emissions[0].pendingSources)
        // Snapshot 2: both done (scoped order: LibriVox first).
        assertEquals(listOf("lv1", "ia1"), emissions[1].books.map { it.id })
        assertTrue(emissions[1].pendingSources.isEmpty())
        // Review B1: exactly ONE complete emission per stream - the FINAL
        // one; intermediate snapshots are complete = false.
        assertTrue(emissions[0].let { !it.complete })
        assertTrue(emissions[1].let { !it.complete })
        assertTrue(emissions[2].complete)
        // Final emission == search() for the SAME query: outcomes,
        // continuations, hasMore and the notes all match.
        val nonStream = discovery.search(query)
        assertEquals(nonStream.books, emissions[2].books)
        assertEquals(
            nonStream.outcomes,
            emissions[2].outcomes,
        )
        assertEquals(nonStream.continuations, emissions[2].continuations)
        assertEquals(nonStream.hasMore, emissions[2].hasMore)
        assertEquals(
            nonStream.outcomes.map { it.detail },
            emissions[2].outcomes.map { it.detail },
        )
        assertTrue(emissions[2].pendingSources.isEmpty())
        assertTrue(emissions[2].complete)
    }

    @Test
    fun searchKeepsTheShortLibriVoxBudgetWhileStreamingUsesTheLongOne() = runTest {
        // Review B2: LibriVox answering at virtual 20s is TIMED_OUT under
        // search()'s 8s budget, but its books arrive through the STREAM
        // (30s budget).
        val (discovery, books) = newRepo(
            settings = AppSettings(enabledSources = listOf("LIBRIVOX")),
        )
        books.delaySources = mapOf(BookSource.LIBRIVOX to 20_000L)
        books.searchResults = mapOf(
            BookSource.LIBRIVOX to listOf(book("lv-slow", BookSource.LIBRIVOX)),
        )
        val searchResults = discovery.search(DiscoveryQuery(text = "t"))
        assertEquals(
            SourceStatus.TIMED_OUT,
            searchResults.outcomes.first { it.source == BookSource.LIBRIVOX }.status,
        )
        val streamed = discovery.searchStream(DiscoveryQuery(text = "t")).toList()
        val finalEmission = streamed.last()
        assertEquals(
            SourceStatus.OK,
            finalEmission.outcomes.first { it.source == BookSource.LIBRIVOX }.status,
        )
        assertEquals(listOf("lv-slow"), finalEmission.books.map { it.id })
    }

    @Test
    fun aSlowSourceIsReportedAsTimedOutWithTheTimeoutWording() = runTest {
        // Review round: a source whose page does not land within ITS budget
        // (LibriVox: 15s, raised from 8s) is TIMED_OUT with the
        // "did not respond in time" wording - not a generic failure.
        val (discovery, books) = newRepo()
        books.hangSources = setOf(BookSource.LIBRIVOX, BookSource.INTERNET_ARCHIVE, BookSource.AKNINGA, BookSource.KNIGAVUHE)
        val results = discovery.search(DiscoveryQuery(text = "t"))
        val timedOut = results.outcomes.filter { it.status == SourceStatus.TIMED_OUT }
        assertTrue("the slow sources time out", timedOut.isNotEmpty())
        assertTrue(
            "the wording distinguishes a timeout",
            timedOut.all { it.detail == "did not respond in time" },
        )
    }

    @Test
    fun aFailingSourceIsReportedAsUnavailable() = runTest {
        val (discovery, books) = newRepo()
        books.throwOnSources = setOf(BookSource.LIBRIVOX)
        val results = discovery.search(DiscoveryQuery(text = "t"))
        val failed = results.outcomes.filter { it.status == SourceStatus.FAILED }
        assertTrue(failed.isNotEmpty())
        assertEquals("unavailable", failed.first().detail)
    }

    @Test
    fun aPageZeroRunNeverLeaksCursorsIntoAnotherQuery() = runTest {
        // Review round 3, major 5: the repository is STATELESS - Home's
        // page-0 query (no cursors) reads page 0 no matter what Search's
        // session carried; cursors live only in the query the caller sends.
        val (discovery, books) = newRepo(
            settings = AppSettings(enabledSources = listOf("KNIGAVUHE")),
        )
        books.searchScript = mapOf(
            BookSource.KNIGAVUHE to listOf(
                org.readaloud.app.domain.model.SourcePage(
                    books = listOf(book("kv1", BookSource.KNIGAVUHE)),
                    fullPage = true,
                    nextCursor = "9",
                ),
            ),
        )
        // Search's session: load-more with the cursor.
        val searchQuery = DiscoveryQuery(text = "search term", sources = listOf(BookSource.KNIGAVUHE))
        discovery.search(searchQuery)
        discovery.search(searchQuery.copy(page = 1, cursors = mapOf(BookSource.KNIGAVUHE to "9")))
        assertEquals(9, books.searchCalls.last().page)
        // Home's page-0 query: no cursors - page 0, unaffected by the above.
        discovery.search(DiscoveryQuery(text = "home feed", sources = listOf(BookSource.KNIGAVUHE)))
        assertEquals("Home's page 0 is untouched by Search's cursors", 0, books.searchCalls.last().page)
    }

    @Test
    fun genreModeOrsThePagesFromCacheFlags() = runTest {
        // F5 review fix 16: genre pages' cache flags OR together instead of
        // the hard-coded fromCache = false.
        val (discovery, books, entities) = newRepoWithEntities()
        entities.vocabulary = mapOf(BookSource.LIBRIVOX to listOf("Drama"))
        books.fromCacheSources = setOf(BookSource.LIBRIVOX)
        val results = discovery.search(
            DiscoveryQuery(genres = listOf("Drama"), sources = listOf(BookSource.LIBRIVOX)),
        )
        assertTrue("the genre page's cache hit surfaces", results.fromCache)
        assertFalse(results.cached) // the device is ONLINE - no offline claim
    }

    @Test
    fun mergeInterleavesPerSourcePagesDeterministically() = runTest {
        val (discovery, books) = newRepo()
        books.searchResults = mapOf(
            BookSource.LIBRIVOX to listOf(book("a", BookSource.LIBRIVOX), book("b", BookSource.LIBRIVOX), book("c", BookSource.LIBRIVOX)),
            BookSource.INTERNET_ARCHIVE to listOf(book("x", BookSource.INTERNET_ARCHIVE), book("y", BookSource.INTERNET_ARCHIVE)),
        )
        val results = discovery.search(DiscoveryQuery(text = "t"))
        assertEquals(
            listOf("a", "x", "b", "y", "c"),
            results.books.map { it.id },
        )
        assertEquals(
            setOf(BookSource.LIBRIVOX, BookSource.INTERNET_ARCHIVE, BookSource.AKNINGA),
            results.outcomes.map { it.source }.toSet(),
        )
        assertTrue(results.outcomes.all { it.status == SourceStatus.OK })
    }

    @Test
    fun dedupeUsesWorkKeyWhenKnownElseRecordingId() = runTest {
        val (discovery, books) = newRepo()
        books.searchResults = mapOf(
            BookSource.LIBRIVOX to listOf(book("a", BookSource.LIBRIVOX, workKey = "WK1")),
            BookSource.INTERNET_ARCHIVE to listOf(book("mirror", BookSource.INTERNET_ARCHIVE, workKey = "WK1")),
        )
        val results = discovery.search(DiscoveryQuery(text = "t"))
        assertEquals(1, results.books.size)
        assertEquals("a", results.books[0].id)
    }

    @Test
    fun scopeToDisabledSourceIsExplainedNotBroadened() = runTest {
        val (discovery, books) = newRepo(settings = AppSettings(enabledSources = listOf("LIBRIVOX")))
        val results = discovery.search(DiscoveryQuery(text = "t", sources = listOf(BookSource.INTERNET_ARCHIVE)))
        assertEquals("disabled-or-unconfigured", results.scopeNote)
        assertTrue(results.books.isEmpty())
        assertTrue(books.searchCalls.isEmpty())
    }

    @Test
    fun zeroEnabledSourcesQueryNothing() = runTest {
        // Only the unconfigured server is "enabled": nothing is eligible.
        val (discovery, books) = newRepo(settings = AppSettings(enabledSources = listOf("ABS_SERVER")))
        val results = discovery.search(DiscoveryQuery(text = "t"))
        assertNull(results.scopeNote)
        assertTrue(results.books.isEmpty())
        assertTrue(books.searchCalls.isEmpty())
        assertTrue(books.browseCalls.isEmpty())
    }

    @Test
    fun browseMergesFeedsAcrossEnabledSources() = runTest {
        val (discovery, books) = newRepo()
        books.browseResults = mapOf(
            BookSource.LIBRIVOX to listOf(book("f1", BookSource.LIBRIVOX)),
            BookSource.INTERNET_ARCHIVE to listOf(book("f2", BookSource.INTERNET_ARCHIVE)),
        )
        val results = discovery.search(DiscoveryQuery())
        assertEquals(listOf("f1", "f2"), results.books.map { it.id })
        assertTrue(results.hasMore)
    }

    @Test
    fun genreRoutesOnlyToSourcesWhoseVocabularyCarriesIt() = runTest {
        val entities = StubEntityRepository()
        val (discovery, books) = repoWithVocab(entities)
        discovery.search(DiscoveryQuery(genres = listOf("fantasy")))
        // "fantasy" is an akniga section: only akniga is queried, the rest is
        // reported unsupported (never silently unfiltered).
        assertEquals(listOf(BookSource.AKNINGA), books.searchCalls.map { it.source })
        assertEquals("fantasy", books.searchCalls[0].genre)
    }

    @Test
    fun knigavuheGenreSlugRoutesOnlyToKnigavuhe() = runTest {
        // K2 genre routing (finding 13): the slug is the canonical token; a
        // genre only Knigavuhe carries routes to it alone, the rest report
        // unsupported with the coverage note (never silently unfiltered).
        val entities = StubEntityRepository()
        entities.vocabulary = mapOf(
            BookSource.KNIGAVUHE to listOf("fantastika", "klassika"),
        )
        val books = StubBookRepository()
        val unified = UnifiedDiscoveryRepository(
            books, entities,
            SettingsRepositoryImpl(newDataStore(
                AppSettings(enabledSources = listOf(
                    "LIBRIVOX", "INTERNET_ARCHIVE", "KNIGAVUHE",
                )),
            )),
            onlineMonitor, StubPlaybackRepository(),
        )
        val results = unified.search(DiscoveryQuery(genres = listOf("fantastika")))
        assertEquals(listOf(BookSource.KNIGAVUHE), books.searchCalls.map { it.source })
        assertEquals("fantastika", books.searchCalls[0].genre)
        assertEquals("genre-coverage", results.coverageNote)
        val unsupported = results.outcomes.filter {
            it.status == SourceStatus.UNSUPPORTED && it.detail == "genre-unsupported"
        }
        assertEquals(
            setOf(BookSource.LIBRIVOX, BookSource.INTERNET_ARCHIVE),
            unsupported.map { it.source }.toSet(),
        )
    }

    private fun repoWithVocab(entities: StubEntityRepository): Pair<UnifiedDiscoveryRepository, StubBookRepository> {
        val books = StubBookRepository()
        entities.vocabulary = mapOf(
            BookSource.LIBRIVOX to listOf("Drama"),
            BookSource.AKNINGA to listOf("fantasy"),
        )
        val unified = UnifiedDiscoveryRepository(
            books, entities,
            SettingsRepositoryImpl(newDataStore(AppSettings())),
            onlineMonitor, StubPlaybackRepository(),
        )
        return unified to books
    }

    @Test
    fun genreModeReportsCoverageNoteWhenSomeSourcesCannotFilter() = runTest {
        val entities = StubEntityRepository()
        entities.vocabulary = mapOf(BookSource.AKNINGA to listOf("fantasy"))
        val (discovery, books) = repoWithVocab(entities)
        val results = discovery.search(DiscoveryQuery(genres = listOf("fantasy")))
        assertEquals("genre-coverage", results.coverageNote)
        val unsupported = results.outcomes.filter {
            it.status == SourceStatus.UNSUPPORTED && it.detail == "genre-unsupported"
        }
        assertEquals(
            setOf(BookSource.LIBRIVOX, BookSource.INTERNET_ARCHIVE),
            unsupported.map { it.source }.toSet(),
        )
        assertTrue(books.searchCalls.all { it.genre == "fantasy" })
    }

    @Test
    fun narrationFacetExcludesSyntheticAndKeepsUnknown() = runTest {
        val (discovery, books) = newRepo()
        books.searchResults = mapOf(
            BookSource.LIBRIVOX to listOf(
                book("human", BookSource.LIBRIVOX).copy(narrationType = org.readaloud.app.domain.model.NarrationType.HUMAN),
                book("synth", BookSource.LIBRIVOX).copy(narrationType = org.readaloud.app.domain.model.NarrationType.SYNTHETIC),
                book("unknown", BookSource.LIBRIVOX),
            ),
        )
        val results = discovery.search(
            DiscoveryQuery(text = "t", narration = org.readaloud.app.domain.model.NarrationType.HUMAN),
        )
        assertEquals(listOf("human", "unknown"), results.books.map { it.id })
        assertTrue(results.localFacetCoverage)
    }

    @Test
    fun durationFacetRangesNeverFoldUnknownIn() = runTest {
        val (discovery, books) = newRepo()
        books.searchResults = mapOf(
            BookSource.LIBRIVOX to listOf(
                book("short", BookSource.LIBRIVOX).copy(durationMs = 60 * 60 * 1000L),
                book("medium", BookSource.LIBRIVOX).copy(durationMs = 5L * 60 * 60 * 1000L),
                book("long", BookSource.LIBRIVOX).copy(durationMs = 30L * 60 * 60 * 1000L),
                book("null", BookSource.LIBRIVOX),
            ),
        )
        val short = discovery.search(DiscoveryQuery(text = "t", duration = org.readaloud.app.domain.model.DurationFacet.SHORT))
        assertEquals(listOf("short"), short.books.map { it.id })
        val unknown = discovery.search(DiscoveryQuery(text = "t", duration = org.readaloud.app.domain.model.DurationFacet.UNKNOWN))
        assertEquals(listOf("null"), unknown.books.map { it.id })
    }

    @Test
    fun listeningFacetUsesLocalPlaybackState() = runTest {
        val playback = StubPlaybackRepository()
        val (discovery, books) = newRepo(playback = playback)
        books.searchResults = mapOf(
            BookSource.LIBRIVOX to listOf(
                book("a", BookSource.LIBRIVOX),
                book("b", BookSource.LIBRIVOX),
                book("c", BookSource.LIBRIVOX),
            ),
        )
        playback.positions = listOf(
            org.readaloud.app.domain.model.PlaybackPosition(
                bookId = "a", bookSource = BookSource.LIBRIVOX, chapterId = "a-ch1",
                positionMs = 1000, updatedAt = 1,
            ),
            org.readaloud.app.domain.model.PlaybackPosition(
                bookId = "b", bookSource = BookSource.LIBRIVOX, chapterId = "b-ch1",
                positionMs = 2000, updatedAt = 2,
            ),
        )
        playback.continueItems = listOf(
            org.readaloud.app.domain.model.ContinueItem(
                book = book("b", BookSource.LIBRIVOX),
                position = org.readaloud.app.domain.model.PlaybackPosition(
                    bookId = "b", bookSource = BookSource.LIBRIVOX, chapterId = "b-ch1",
                    positionMs = 2000, updatedAt = 2,
                ),
                chapterIndex = 0,
                chapterCount = 1,
                progressFraction = 1f,
                isFinished = true,
            ),
        )
        fun ids(facet: org.readaloud.app.domain.model.ListeningFacet) = kotlinx.coroutines.runBlocking {
            discovery.search(DiscoveryQuery(text = "t", listening = facet)).books.map { it.id }
        }
        // a = in progress, b = completed, c = not started; the facets partition.
        assertEquals(listOf("c"), ids(org.readaloud.app.domain.model.ListeningFacet.NOT_STARTED))
        assertEquals(listOf("a"), ids(org.readaloud.app.domain.model.ListeningFacet.IN_PROGRESS))
        assertEquals(listOf("b"), ids(org.readaloud.app.domain.model.ListeningFacet.COMPLETED))
    }

    @Test
    fun removedFinishedBookKeepsItsFacetClassification() = runTest {
        // Continue-listing removal design 4.2 (UNCHANGED by contract): the
        // discovery listening facet reflects true listening state - removal
        // must not flip a book's classification (no COMPLETED -> IN_PROGRESS).
        val playback = StubPlaybackRepository()
        val (discovery, books) = newRepo(playback = playback)
        books.searchResults = mapOf(
            BookSource.LIBRIVOX to listOf(book("a", BookSource.LIBRIVOX)),
        )
        val removedFinished = org.readaloud.app.domain.model.PlaybackPosition(
            bookId = "a", bookSource = BookSource.LIBRIVOX, chapterId = "a-ch1",
            positionMs = 2000, updatedAt = 2, removedAt = 3,
        )
        playback.positions = listOf(removedFinished)
        playback.continueItems = listOf(
            org.readaloud.app.domain.model.ContinueItem(
                book = book("a", BookSource.LIBRIVOX),
                position = removedFinished,
                chapterIndex = 0,
                chapterCount = 1,
                progressFraction = 1f,
                isFinished = true,
            ),
        )
        fun ids(facet: org.readaloud.app.domain.model.ListeningFacet) = kotlinx.coroutines.runBlocking {
            discovery.search(DiscoveryQuery(text = "t", listening = facet)).books.map { it.id }
        }
        assertEquals(listOf("a"), ids(org.readaloud.app.domain.model.ListeningFacet.COMPLETED))
        assertEquals(emptyList<String>(), ids(org.readaloud.app.domain.model.ListeningFacet.IN_PROGRESS))
        assertEquals(emptyList<String>(), ids(org.readaloud.app.domain.model.ListeningFacet.NOT_STARTED))
    }

    @Test
    fun sortsPlaceUnknownAfterKnownConsistently() = runTest {
        val (discovery, books) = newRepo()
        books.searchResults = mapOf(
            BookSource.LIBRIVOX to listOf(
                book("noDur", BookSource.LIBRIVOX),
                book("hasDur", BookSource.LIBRIVOX).copy(durationMs = 3600_000L),
            ),
        )
        val byDuration = discovery.search(
            DiscoveryQuery(text = "t", sort = org.readaloud.app.domain.model.DiscoverySort.DURATION),
        )
        assertEquals(listOf("hasDur", "noDur"), byDuration.books.map { it.id })
    }

    @Test
    fun offlineResultsAreMarkedCached() = runTest {
        // Design 7.4: cached discovery is marked appropriately - never
        // labelled confirmed live.
        val books = StubBookRepository()
        books.searchResults = mapOf(BookSource.LIBRIVOX to listOf(book("a", BookSource.LIBRIVOX)))
        val unified = UnifiedDiscoveryRepository(
            books, StubEntityRepository(),
            SettingsRepositoryImpl(newDataStore(AppSettings())),
            object : NetworkMonitor {
                override val isOnline = flowOf(false)
                override val isOnWifiFlow = kotlinx.coroutines.flow.flowOf(true)
                override fun isCurrentlyOnline(): Boolean = false
                override fun isOnWifi(): Boolean = false
            },
            StubPlaybackRepository(),
        )
        val results = unified.search(DiscoveryQuery(text = "t"))
        assertTrue(results.cached)
    }

    @Test
    fun failedFetchReportsTheSourceAndOthersSurvive() = runTest {
        // Review remediation F5.0: a failed fetch throws from the repository;
        // the federation maps it to the source's outcome - never to an empty
        // page that reads as "no results".
        val (discovery, books) = newRepo()
        books.searchResults = mapOf(
            BookSource.LIBRIVOX to listOf(book("a", BookSource.LIBRIVOX)),
            BookSource.INTERNET_ARCHIVE to listOf(book("x", BookSource.INTERNET_ARCHIVE)),
        )
        books.throwOnSources = setOf(BookSource.AKNINGA)
        val results = discovery.search(DiscoveryQuery(text = "t"))
        assertEquals(listOf("a", "x"), results.books.map { it.id })
        val aknigaOutcome = results.outcomes.single { it.source == BookSource.AKNINGA }
        assertEquals(SourceStatus.FAILED, aknigaOutcome.status)
        assertTrue(results.outcomes.filter { it.status == SourceStatus.OK }.map { it.source }
            .containsAll(listOf(BookSource.LIBRIVOX, BookSource.INTERNET_ARCHIVE)))
    }

    @Test
    fun fullPageDrivesTextModeHasMore() = runTest {
        // Review remediation F5.0: load-more reads the page's own fullPage
        // verdict, never books.size >= pageSize - a full source page whose
        // books were filtered still says "more may exist".
        val (discovery, books) = newRepo()
        books.searchResults = mapOf(
            BookSource.LIBRIVOX to listOf(book("a", BookSource.LIBRIVOX)),
        )
        books.fullPageSources = setOf(BookSource.LIBRIVOX)
        val results = discovery.search(DiscoveryQuery(text = "t"))
        assertTrue(results.hasMore)

        books.fullPageSources = emptySet()
        val notFull = discovery.search(DiscoveryQuery(text = "t"))
        assertFalse(notFull.hasMore)
    }

    @Test
    fun entityFanoutMergesRefsFromSupportingSources() = runTest {
        val entities = StubEntityRepository()
        entities.supported = setOf(BookSource.ABS_SERVER)
        entities.results = EntitySearchResults(
            authors = listOf(
                EntityRef(EntityPageKind.AUTHOR, BookSource.ABS_SERVER, "abs-a1", "Some Author", 3),
            ),
        )
        val books = StubBookRepository()
        val unified = UnifiedDiscoveryRepository(
            books, entities,
            SettingsRepositoryImpl(
                newDataStore(AppSettings(absUrl = "http://abs.example", absUsername = "tester")),
            ),
            onlineMonitor, StubPlaybackRepository(),
        )
        val results = unified.search(DiscoveryQuery(text = "author"))
        assertEquals(1, results.authors.size)
        assertEquals("Some Author", results.authors[0].name)
    }

    @Test
    fun rawRecordingsPreserveEveryOptionAcrossWorkDedup() = runTest {
        // Discovery design section 4: per-recording rows survive federation
        // and append for the new presentation consumer, while the legacy
        // work-deduped projection keeps its existing callers' behaviour.
        val (discovery, books) = newRepo()
        books.searchResults = mapOf(
            BookSource.LIBRIVOX to listOf(book("lv1", BookSource.LIBRIVOX, workKey = "OL123W")),
            BookSource.INTERNET_ARCHIVE to
                listOf(book("ia1", BookSource.INTERNET_ARCHIVE, workKey = "OL123W")),
        )

        val results = discovery.search(DiscoveryQuery(text = "title"))

        // Legacy projection: work-deduped, first (highest-ranked) copy wins.
        assertEquals(listOf("lv1"), results.books.map { it.id })
        // Preserved rows: BOTH recordings of the same work survive.
        assertEquals(setOf("lv1", "ia1"), results.rawRecordings.map { it.id }.toSet())
    }

    @Test
    fun rawRecordingsKeepAlternatesThatFiltersWouldOtherwiseHide() = runTest {
        // Design: grouping runs AFTER recording-specific filtering, so a valid
        // alternate survives even when the deduped representative did not.
        val (discovery, books) = newRepo()
        books.searchResults = mapOf(
            BookSource.LIBRIVOX to listOf(
                book("lv1", BookSource.LIBRIVOX, workKey = "OL9W"),
                book("lv2", BookSource.LIBRIVOX, workKey = "OL9W"),
            ),
        )

        val results = discovery.search(
            DiscoveryQuery(text = "title", narration = NarrationType.HUMAN),
        )

        // Both rows are HUMAN-unknown (kept by the explicit-unknown rule) and
        // both are preserved for grouping; the deduped list shows one.
        assertEquals(1, results.books.size)
        assertEquals(2, results.rawRecordings.size)
    }

    @Test
    fun eligibleRecordingRepresentsItsWorkWhenTheFirstEditionIsTooLong() = runTest {
        val (discovery, books) = newRepo()
        books.searchResults = mapOf(
            BookSource.LIBRIVOX to listOf(
                book("longer", BookSource.LIBRIVOX, workKey = "OL123W").copy(durationMs = 612 * 60_000L),
                book("matching", BookSource.LIBRIVOX, workKey = "OL123W").copy(durationMs = 564 * 60_000L),
            ),
        )

        val results = discovery.search(
            DiscoveryQuery(text = "title", duration = org.readaloud.app.domain.model.DurationFacet.MEDIUM),
        )

        assertEquals(listOf("matching"), results.books.map { it.id })
        assertEquals(listOf("matching"), results.rawRecordings.map { it.id })
    }

    // --- D02 (plan policy "Final provider switched off" / design review 1:
    // "Empty discovery scope currently means all enabled sources. An empty
    // authorised set must short-circuit."): with EXPLICIT empty persisted, no
    // query reaches any source - scoped or unscoped, the scope resolves to
    // nothing and the search short-circuits before the fan-out. ---

    @Test
    fun explicitEmptyScopeRunsNoSourceQueries() = runTest {
        val (discovery, books) = newRepo(
            settings = AppSettings(
                enabledSources = emptyList(),
                discoverySourceMode = org.readaloud.app.domain.model.DiscoverySourceMode.EXPLICIT,
            ),
        )
        books.searchResults = mapOf(BookSource.LIBRIVOX to listOf(book("a", BookSource.LIBRIVOX)))

        val results = discovery.search(DiscoveryQuery(text = "title"))

        // Zero eligible requests: no source was contacted, the result is an
        // honest empty (complete, no books, no outcomes).
        assertTrue(books.searchCalls.isEmpty())
        assertTrue(books.browseCalls.isEmpty())
        assertTrue(results.books.isEmpty())
        assertTrue(results.outcomes.isEmpty())
        assertTrue(results.complete)
    }

    @Test
    fun explicitEmptyScopeExplainsAScopedQueryWithoutFanOut() = runTest {
        val (discovery, books) = newRepo(
            settings = AppSettings(
                enabledSources = emptyList(),
                discoverySourceMode = org.readaloud.app.domain.model.DiscoverySourceMode.EXPLICIT,
            ),
        )
        books.searchResults = mapOf(BookSource.LIBRIVOX to listOf(book("a", BookSource.LIBRIVOX)))

        // A saved-search scope naming specific sources: explained, never
        // broadened, and still zero requests (design 7.1).
        val results = discovery.search(
            DiscoveryQuery(text = "title", sources = listOf(BookSource.LIBRIVOX, BookSource.AKNINGA)),
        )

        assertTrue(books.searchCalls.isEmpty())
        assertTrue(books.browseCalls.isEmpty())
        assertTrue(results.books.isEmpty())
        assertEquals("disabled-or-unconfigured", results.scopeNote)
        assertTrue(results.complete)
    }

    @Test
    fun legacyEmptyListStillRunsTheDefaultFanOut() = runTest {
        // Guard for the OTHER policy rows: without the EXPLICIT mode the
        // legacy empty list must keep its lenient all-enabled meaning - the
        // short-circuit never silently swallows pre-D02 installs.
        val (discovery, books) = newRepo(
            settings = AppSettings(enabledSources = emptyList()),
        )
        books.searchResults = mapOf(BookSource.LIBRIVOX to listOf(book("a", BookSource.LIBRIVOX)))

        val results = discovery.search(DiscoveryQuery(text = "title"))

        assertTrue(books.searchCalls.isNotEmpty())
        assertEquals(listOf("a"), results.books.map { it.id })
    }

    // --- Canonical genre execution (DiscoveryGenres IDs -> per-source tokens) ---

    @Test
    fun canonicalGenreRoutesPerSourceTokensAndNeverSendsRawIdOrUnfiltered() = runTest {
        val entities = StubEntityRepository()
        entities.vocabulary = mapOf(
            BookSource.AKNINGA to listOf("fantasy"),
            BookSource.KNIGAVUHE to listOf("fantastika"),
            BookSource.LIBRIVOX to listOf("Science Fiction"),
            BookSource.ABS_SERVER to listOf("Science Fiction & Fantasy"),
        )
        val settings = AppSettings(
            enabledSources = listOf(
                "AKNINGA", "KNIGAVUHE", "LIBRIVOX", "ABS_SERVER",
                "INTERNET_ARCHIVE", "LITRES",
            ),
            absUrl = "https://abs.example",
            absUsername = "tester",
        )
        val (discovery, books) = newRepo(entities = entities, settings = settings)
        books.searchResults = mapOf(
            BookSource.LIBRIVOX to listOf(book("lv-1", BookSource.LIBRIVOX)),
        )
        books.fullPageSources = setOf(BookSource.AKNINGA)

        val results = discovery.search(
            DiscoveryQuery(canonicalGenreIds = listOf("fantasy_scifi"), includeEntities = false),
        )

        val bySource = books.searchCalls.groupBy({ it.source }, { it.genre })
        assertEquals(listOf("fantasy"), bySource[BookSource.AKNINGA])
        assertEquals(listOf("fantastika"), bySource[BookSource.KNIGAVUHE])
        assertEquals(listOf("Science Fiction"), bySource[BookSource.LIBRIVOX])
        assertEquals(listOf("Science Fiction & Fantasy"), bySource[BookSource.ABS_SERVER])
        assertFalse(bySource.containsKey(BookSource.INTERNET_ARCHIVE))
        assertFalse(bySource.containsKey(BookSource.LITRES))
        // Never raw canonical ID, never unfiltered search or browse fallback.
        assertTrue(books.searchCalls.none { it.genre == "fantasy_scifi" })
        assertTrue(books.searchCalls.none { it.genre.isNullOrBlank() })
        assertTrue(books.browseCalls.isEmpty())

        assertEquals("genre-coverage", results.coverageNote)
        val unsupported = results.outcomes.filter {
            it.status == SourceStatus.UNSUPPORTED && it.detail == "genre-unsupported"
        }.map { it.source }.toSet()
        assertEquals(setOf(BookSource.INTERNET_ARCHIVE, BookSource.LITRES), unsupported)
        // hasMore comes from fullPage, never books.isNotEmpty().
        assertTrue(results.hasMore)

        // Without fullPage on any source, non-empty books alone do not mean hasMore.
        books.fullPageSources = emptySet()
        books.searchResults = mapOf(
            BookSource.AKNINGA to listOf(book("ak-1", BookSource.AKNINGA)),
        )
        val notFull = discovery.search(
            DiscoveryQuery(canonicalGenreIds = listOf("fantasy_scifi"), includeEntities = false),
        )
        assertTrue(notFull.books.isNotEmpty())
        assertFalse(notFull.hasMore)
    }

    @Test
    fun canonicalGenreSkipsSourceWhenItsVocabLacksMappedToken() = runTest {
        val entities = StubEntityRepository()
        // ABS mapped token "Science Fiction & Fantasy" is NOT in ABS vocab.
        entities.vocabulary = mapOf(
            BookSource.ABS_SERVER to listOf("Classics"),
            BookSource.AKNINGA to listOf("fantasy"),
        )
        val settings = AppSettings(
            enabledSources = listOf("AKNINGA", "ABS_SERVER"),
            absUrl = "https://abs.example",
            absUsername = "tester",
        )
        val (discovery, books) = newRepo(entities = entities, settings = settings)

        val results = discovery.search(
            DiscoveryQuery(canonicalGenreIds = listOf("fantasy_scifi"), includeEntities = false),
        )

        assertEquals(listOf(BookSource.AKNINGA), books.searchCalls.map { it.source })
        val unsupported = results.outcomes.single { it.source == BookSource.ABS_SERVER }
        assertEquals(SourceStatus.UNSUPPORTED, unsupported.status)
        assertEquals("genre-unsupported", unsupported.detail)
        assertEquals("genre-coverage", results.coverageNote)
    }

    @Test
    fun unknownCanonicalGenreIdRunsZeroSearchesAndReportsUnsupported() = runTest {
        val entities = StubEntityRepository()
        val (discovery, books) = repoWithVocab(entities)

        val results = discovery.search(
            DiscoveryQuery(canonicalGenreIds = listOf("not_a_genre"), includeEntities = false),
        )

        assertTrue(books.searchCalls.isEmpty())
        assertTrue(books.browseCalls.isEmpty())
        assertTrue(results.books.isEmpty())
        assertFalse(results.hasMore)
        assertEquals("genre-coverage", results.coverageNote)
        assertTrue(results.outcomes.isNotEmpty())
        assertTrue(
            results.outcomes.all {
                it.status == SourceStatus.UNSUPPORTED && it.detail == "genre-unsupported"
            },
        )
    }
}