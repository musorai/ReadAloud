package org.readaloud.app.testing

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

// (map/update imported above for the live positions flow)
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.CacheStats
import org.readaloud.app.domain.model.Chapter
import org.readaloud.app.domain.model.ContinueItem
import org.readaloud.app.domain.model.DownloadedBook
import org.readaloud.app.domain.model.PlaybackPosition
import org.readaloud.app.domain.model.SearchQuery
import org.readaloud.app.domain.model.SourcePreference
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.domain.repository.DownloadRepository
import org.readaloud.app.domain.repository.PlaybackRepository
import org.readaloud.app.domain.repository.SettingsRepository

/**
 * In-memory fakes for E2E tests (Task 1.5). Deterministic, no network.
 * Fixtures mirror the shapes the real repositories produce.
 */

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
    var throwOnSearch: Exception? = null
    var throwOnDetails: Exception? = null
    var lastSearchQuery: SearchQuery? = null

    /** Every search() call, in order - lets tests assert multi-genre query fan-out. */
    val searchQueries = mutableListOf<SearchQuery>()

    override suspend fun search(query: SearchQuery): List<Book> {
        searchQueries.add(query)
        lastSearchQuery = query
        throwOnSearch?.let { throw it }
        return if (query.query.isBlank()) books else books.filter {
            it.title.contains(query.query, ignoreCase = true) || it.author.contains(query.query, ignoreCase = true)
        }.ifEmpty { books }
    }

    override suspend fun getBookDetails(bookId: String, source: BookSource): BookDetails {
        throwOnDetails?.let { throw it }
        return detailsToReturn ?: BookDetails(
            book = books.first { it.id == bookId && it.source == source },
            chapters = fakeChapters(bookId, source),
        )
    }

    override suspend fun getNewReleases(source: BookSource, page: Int): List<Book> =
        // Simulate feed exhaustion: page 0 has content, later pages are empty
        if (page == 0) books else emptyList()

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

    val saveCalls = mutableListOf<PlaybackPosition>()

    /** Seeded by tests that exercise the Home continue-listening list. */
    val continueItems = MutableStateFlow<List<ContinueItem>>(emptyList())

    fun seedPosition(position: PlaybackPosition) {
        positionsState.update { it + (key(position) to position) }
    }

    fun resetAll() {
        positionsState.value = emptyMap()
        saveCalls.clear()
        continueItems.value = emptyList()
    }

    private fun key(p: PlaybackPosition) = "${p.bookSource.name}:${p.bookId}"
    private fun key(bookId: String, source: BookSource) = "${source.name}:$bookId"

    override fun observePosition(bookId: String, source: BookSource): Flow<PlaybackPosition?> =
        positionsState.map { it[key(bookId, source)] }

    override suspend fun getPosition(bookId: String, source: BookSource): PlaybackPosition? =
        positionsState.value[key(bookId, source)]

    override suspend fun savePosition(position: PlaybackPosition) {
        saveCalls.add(position)
        seedPosition(position)
    }

    override suspend fun clearPosition(bookId: String, source: BookSource) {
        positionsState.update { it - key(bookId, source) }
    }

    override suspend fun getMostRecentPosition(): PlaybackPosition? =
        positionsState.value.values.maxByOrNull { it.updatedAt }

    override fun observeAllPositions(): Flow<List<PlaybackPosition>> =
        positionsState.map { it.values.toList() }

    override fun observeContinueListening(includeFinished: Boolean): Flow<List<ContinueItem>> =
        continueItems
}

class FakeDownloadRepository : DownloadRepository {
    val downloads = MutableStateFlow<List<DownloadedBook>>(emptyList())
    val stats = MutableStateFlow(CacheStats(usedBytes = 0, limitBytes = AppSettings.DEFAULT_CACHE_LIMIT_BYTES, bookCount = 0))
    val cancelledBooks = mutableListOf<String>()
    val deletedBooks = mutableListOf<String>()
    val pinnedBooks = mutableSetOf<String>()

    override suspend fun downloadBook(bookId: String, source: BookSource, chapters: List<Chapter>) { /* no-op in tests */ }

    override suspend fun downloadChapter(chapter: Chapter) { /* no-op in tests */ }

    override fun getDownloadedBooks(): Flow<List<DownloadedBook>> = downloads

    override suspend fun cancelBook(bookId: String) {
        cancelledBooks.add(bookId)
    }

    override suspend fun deleteDownload(bookId: String, source: BookSource) {
        deletedBooks.add("$source:$bookId")
    }

    override suspend fun setPinned(bookId: String, source: BookSource, pinned: Boolean) {
        if (pinned) pinnedBooks.add("$source:$bookId") else pinnedBooks.remove("$source:$bookId")
    }

    override suspend fun enforceCacheLimit() { /* no-op in tests */ }

    override fun getCacheStats(): Flow<CacheStats> = stats
}

class FakeSettingsRepository : SettingsRepository {
    val state = MutableStateFlow(AppSettings())

    override val settings: Flow<AppSettings> = state

    override suspend fun setPreferredSource(preference: SourcePreference) {
        state.update { it.copy(preferredSource = preference) }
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
}