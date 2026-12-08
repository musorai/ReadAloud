package org.readaloud.app.data.repository

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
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
import org.readaloud.app.domain.model.SearchQuery
import org.readaloud.app.domain.model.SourceStatus
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.domain.repository.EntitySearchRepository
import org.readaloud.app.data.local.prefs.SettingsRepositoryImpl

/**
 * Unified catalogue federation rules (UNIFIED_DISCOVER_DESIGN.md 7), tested
 * without a UI: deterministic merge order, dedupe, scope explanation, genre
 * routing honesty and entity fan-out.
 */
class DiscoveryFederationTest {

    // --- stubs ---

    private class StubBookRepository : BookRepository {
        val searchCalls = mutableListOf<SearchQuery>()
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

        override suspend fun search(query: SearchQuery): org.readaloud.app.domain.model.SourcePage {
            if (query.source in throwOnSources) throw java.io.IOException("boom")
            if (query.source in offlineSources) throw org.readaloud.app.domain.model.OfflineException()
            searchCalls.add(query)
            val books = searchResults[query.source] ?: emptyList()
            return org.readaloud.app.domain.model.SourcePage(
                books = books,
                fullPage = query.source in fullPageSources,
                partial = query.source in partialSources,
            )
        }

        override suspend fun getBookDetails(bookId: String, source: BookSource): BookDetails =
            throw UnsupportedOperationException()

        override suspend fun getNewReleases(
            source: BookSource,
            page: Int,
        ): org.readaloud.app.domain.model.SourcePage {
            if (source in throwOnSources) throw java.io.IOException("boom")
            browseCalls.add(source)
            val books = browseResults[source] ?: emptyList()
            return org.readaloud.app.domain.model.SourcePage(
                books = books,
                fullPage = source in fullPageSources,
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
        override suspend fun booksFor(target: org.readaloud.app.domain.model.EntityRefTarget): List<Book> =
            emptyList()

        override suspend fun genreSuggestions(source: BookSource): List<String> =
            vocabulary[source] ?: emptyList()
    }

    private class StubPlaybackRepository : org.readaloud.app.domain.repository.PlaybackRepository {
        var positions: List<org.readaloud.app.domain.model.PlaybackPosition> = emptyList()
        var continueItems: List<org.readaloud.app.domain.model.ContinueItem> = emptyList()

        override fun observePosition(
            bookId: String,
            source: BookSource,
        ): Flow<org.readaloud.app.domain.model.PlaybackPosition?> =
            flowOf(positions.firstOrNull { it.bookId == bookId && it.bookSource == source })

        override suspend fun getPosition(
            bookId: String,
            source: BookSource,
        ): org.readaloud.app.domain.model.PlaybackPosition? =
            positions.firstOrNull { it.bookId == bookId && it.bookSource == source }

        override suspend fun savePosition(position: org.readaloud.app.domain.model.PlaybackPosition) {}
        override suspend fun clearPosition(
            bookId: String,
            source: BookSource,
        ) {}

        override suspend fun getMostRecentPosition():
            org.readaloud.app.domain.model.PlaybackPosition? = positions.maxByOrNull { it.updatedAt }

        override fun observeAllPositions():
            Flow<List<org.readaloud.app.domain.model.PlaybackPosition>> = flowOf(positions)

        override fun observeContinueListening(
            includeFinished: Boolean,
        ): Flow<List<org.readaloud.app.domain.model.ContinueItem>> =
            flowOf(if (includeFinished) continueItems else continueItems.filter { !it.isFinished })

        // Continue-listing removal members: the federation tests never remove
        // anything; the no-ops keep the stub compiling (R0 compile split).
        override suspend fun removeFromContinue(
            bookId: String,
            source: BookSource,
        ) {}
        override suspend fun restoreFromContinue(
            bookId: String,
            source: BookSource,
        ) {}
        override suspend fun permanentlyDelete(
            bookId: String,
            source: BookSource,
        ) {}
        override fun observeTrashed():
            Flow<List<org.readaloud.app.domain.model.PlaybackPosition>> = flowOf(emptyList())
        override fun observeTrashedContinue():
            Flow<List<org.readaloud.app.domain.model.ContinueItem>> = flowOf(emptyList())
        override suspend fun getMostRecentActivePosition():
            org.readaloud.app.domain.model.PlaybackPosition? = positions
            .filter { it.removedAt == null }
            .maxByOrNull { it.updatedAt }
    }

    private val onlineMonitor = object : NetworkMonitor {
        override val isOnline = flowOf(true)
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
            androidx.datastore.preferences.core.stringPreferencesKey("enabled_sources") to
                settings.enabledSources.joinToString(","),
            androidx.datastore.preferences.core.stringPreferencesKey("preferred_languages") to
                settings.preferredLanguages.joinToString(","),
        )
        return prefs
    }

    private fun book(id: String, source: BookSource, workKey: String? = null) = Book(
        id = id, source = source, title = "Title $id", author = "Author", workKey = workKey,
    )

    // --- tests ---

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
            SettingsRepositoryImpl(newDataStore(AppSettings(absUrl = "http://abs.example"))),
            onlineMonitor, StubPlaybackRepository(),
        )
        val results = unified.search(DiscoveryQuery(text = "author"))
        assertEquals(1, results.authors.size)
        assertEquals("Some Author", results.authors[0].name)
    }
}