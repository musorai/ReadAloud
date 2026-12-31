// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import org.readaloud.app.data.local.db.dao.BookDao
import org.readaloud.app.data.local.db.dao.ChapterDao
import org.readaloud.app.data.local.BookCache
import org.readaloud.app.data.local.toDomain
import org.readaloud.app.data.local.toEntity
import org.readaloud.app.data.remote.NetworkMonitor
import org.readaloud.app.data.remote.internetarchive.InternetArchiveApi
import org.readaloud.app.data.remote.internetarchive.InternetArchiveQuery
import org.readaloud.app.data.remote.internetarchive.toBook
import org.readaloud.app.data.remote.internetarchive.toBookDetails
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.Eligibility
import org.readaloud.app.domain.model.EligibilityManifest
import org.readaloud.app.domain.model.IaAudioType
import org.readaloud.app.data.remote.internetarchive.dto.IADoc
import org.readaloud.app.domain.model.SearchQuery
import org.readaloud.app.domain.model.SourcePage
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.domain.repository.SettingsRepository
import org.readaloud.app.util.catching

class InternetArchiveBookNotfoundException(bookId: String) : Exception("Internet Archive item not found: $bookId")

/**
 * Internet Archive as a [BookSource]: the multilingual backbone. Search/browse are
 * restricted to the manifest-approved collections (currently librivoxaudio), so the
 * source is a curated catalogue, not an unrestricted Archive browser. Language
 * filtering is server-side using IA's ISO 639-2 index; the user's preferred
 * language tags are converted to 639-2 for the query (DESIGN.md "Language settings").
 *
 * If the eligibility manifest cannot be read or approves nothing, search returns
 * empty rather than falling back to unapproved content: unknown rights never imply
 * permission.
 */
@Singleton
class InternetArchiveBookRepository internal constructor(
    private val api: InternetArchiveApi,
    private val bookDao: BookDao,
    private val chapterDao: ChapterDao,
    private val bookCache: BookCache,
    private val networkMonitor: NetworkMonitor,
    private val settingsRepository: SettingsRepository,
    private val json: Json,
    /** Null in production: the manifest comes from the context's assets. */
    private val context: Context?,
    /** JVM-test seam: the manifest JSON itself (the asset's exact content). */
    private val manifestText: String?,
) : BookRepository {

    @Inject
    constructor(
        api: InternetArchiveApi,
        bookDao: BookDao,
        chapterDao: ChapterDao,
        bookCache: BookCache,
        networkMonitor: NetworkMonitor,
        settingsRepository: SettingsRepository,
        json: Json,
        @ApplicationContext context: Context,
    ) : this(
        api, bookDao, chapterDao, bookCache, networkMonitor, settingsRepository, json,
        context, null,
    )

    private val manifest: EligibilityManifest by lazy { loadManifest() }

    private val approvedCollections: List<String> by lazy {
        Eligibility.playableCollections(manifest, BookSource.INTERNET_ARCHIVE).map { it.id }
    }

    fun hasApprovedNewReleaseCollections(): Boolean = approvedCollections.isNotEmpty()

    /** (term|language) -> tagged hit count for the audiobooks-first merge. */
    private var taggedCountCache: Pair<String, Int>? = null

    private fun loadManifest(): EligibilityManifest {
        if (manifestText != null) {
            return json.decodeFromString(EligibilityManifest.serializer(), manifestText)
        }
        return catching {
            context!!.assets.open(MANIFEST_ASSET).bufferedReader().use { stream ->
                json.decodeFromString(EligibilityManifest.serializer(), stream.readText())
            }
        }.getOrDefault(EligibilityManifest())
    }

    override suspend fun search(query: SearchQuery): SourcePage {
        require(query.source == BookSource.INTERNET_ARCHIVE) {
            "InternetArchiveBookRepository cannot search " + query.source
        }
        val collections = approvedCollections
        if (!networkMonitor.isCurrentlyOnline()) {
            // Review remediation F5.0: no cached search pages exist for this
            // source, so offline means an offline ERROR, never an empty page.
            throw org.readaloud.app.domain.model.OfflineException()
        }
        if (collections.isEmpty()) {
            // Documented rights stance: an empty manifest approves nothing,
            // and unknown rights never imply permission - this is a REAL
            // empty page, not a failure.
            return SourcePage(books = emptyList())
        }
        // Language facet: the query override wins over the stored preference
        // (null override = settings default; empty override = all languages).
        val langOverride = query.languageOverride
            ?: settingsRepository.settings.first().preferredLanguages
        val langClause = InternetArchiveQuery.languageClause(langOverride)
        val term = query.query.trim().ifEmpty { null }
        val baseSort = if (query.query.isBlank()) listOf("publicdate desc") else emptyList()
        return when (query.audioType) {
            // F8-review user report: with a term, "All audio" orders TAGGED
            // audiobook items first and everything else after - the exact
            // tagged/rest split and pagination of AUDIOBOOKS (the split is an
            // exact set difference, so no item repeats and none is lost at
            // the boundary). Plain IA relevance put single-chapter uploads,
            // foreign editions and news clips above the real LibriVox
            // audiobooks on the first screen.
            IaAudioType.ALL ->
                if (term != null) {
                    searchAudiobooksFirst(
                        collections, term, langClause, query.page, query.pageSize,
                        audioType = query.audioType, useQueryCache = query.useQueryCache,
                    )
                } else {
                    // Browse (no term) keeps publicdate desc: the feed IS a
                    // recency feed - tagged-first would reorder "recent"
                    // into audiobook-first and change its meaning.
                    val (docs, numFound) = fetchDocsResult(
                        InternetArchiveQuery.build(collections, term, langClause),
                        query.page, query.pageSize, baseSort,
                    )
                    pageFrom(docs, numFound, query)
                }

            IaAudioType.PODCASTS -> {
                val (docs, numFound) = fetchDocsResult(
                    InternetArchiveQuery.buildWithExtras(
                        collections, term, langClause, listOf(InternetArchiveQuery.podcastClause()),
                    ),
                    query.page, query.pageSize, baseSort,
                )
                pageFrom(docs, numFound, query)
            }

            // Tagged audiobooks first, untagged audio after (owner decision
            // 2026-12-06): the tagged/rest split is an exact set difference,
            // so the merged list never repeats an item.
            IaAudioType.AUDIOBOOKS ->
                searchAudiobooksFirst(
                    collections, term, langClause, query.page, query.pageSize,
                    audioType = query.audioType, useQueryCache = query.useQueryCache,
                )
        }
    }

    /** [SourcePage] from one fetched window: fullPage when the index holds more. */
    private fun pageFrom(docs: List<IADoc>, numFound: Int, query: SearchQuery): SourcePage {
        val books = docs.map { it.toBook() }
        val fullPage = numFound > query.page * query.pageSize + docs.size
        return SourcePage(
            books = books,
            fullPage = fullPage,
            nextCursor = if (fullPage) (query.page + 1).toString() else null,
        )
    }

    /** One page fetch with the index total; IA advancedsearch is 1-based. */
    private suspend fun fetchDocsResult(
        q: String,
        page: Int,
        rows: Int,
        sort: List<String>,
    ): Pair<List<IADoc>, Int> =
        api.advancedSearch(
            query = q,
            fields = SEARCH_FIELDS,
            rows = rows,
            page = page + 1,
            sort = sort,
        ).response.let { it.docs to it.numFound }

    /**
     * Merged "audiobooks first" pagination. The concatenated list is
     * tagged[0..T) + rest[0..R); a requested window [page*P, page*P+P) is
     * served by at most two fetches: the aligned tagged page (trimmed at T)
     * and the rest page at its own constant misalignment (trimmed at the
     * front). T is fetched once per term+language and cached; a failed count
     * degrades to rest-only rather than duplicating tagged items. fullPage is
     * the merged index's fullness (review remediation F5.0).
     */
    private suspend fun searchAudiobooksFirst(
        collections: List<String>,
        term: String?,
        langClause: String?,
        page: Int,
        pageSize: Int,
        audioType: org.readaloud.app.domain.model.IaAudioType,
        useQueryCache: Boolean,
    ): SourcePage {
        val offset = page * pageSize
        // Review A6: the modes' REST indices differ (AUDIOBOOKS also excludes
        // podcasts), so the tagged-count cache key includes the mode and the
        // two modes can never share counts.
        val cacheKey = "${audioType.name}|$term|$langClause"
        val taggedClause = listOf(InternetArchiveQuery.audiobookTaggedClause())
        var taggedCountFailed = false
        val taggedQuery = InternetArchiveQuery.buildWithExtras(
            collections, term, langClause, taggedClause,
        )
        // Review A5: the separate rows=1 count probe is gone. On a cache
        // miss the TAGGED PAGE is fetched first and its numFound IS the
        // tagged total - one request instead of two. On a hit only the
        // window is fetched.
        val cachedTotal = taggedCountCache?.takeIf { useQueryCache && it.first == cacheKey }?.second
        var taggedTotal = cachedTotal ?: 0
        var taggedDocs: List<org.readaloud.app.data.remote.internetarchive.dto.IADoc> = emptyList()
        if (cachedTotal == null) {
            catching {
                fetchDocsResult(taggedQuery, page, pageSize, emptyList())
            }.fold(
                onSuccess = { (docs, total) ->
                    taggedDocs = docs
                    taggedTotal = total
                    if (useQueryCache) taggedCountCache = cacheKey to total
                },
                onFailure = { taggedCountFailed = true },
            )
        }

        val taggedTo = minOf(offset + pageSize, taggedTotal)
        val taggedBooks = if (taggedTo > offset) {
            if (cachedTotal != null) {
                // Cache hit: the total came from the cache - fetch the window.
                fetchDocsResult(
                    taggedQuery, page, pageSize, emptyList(),
                ).first
            } else {
                taggedDocs
            }
        } else {
            emptyList()
        }
            .take((taggedTo - offset).coerceAtLeast(0))
            .map { it.toBook() }

        val need = pageSize - taggedBooks.size
        if (need <= 0) {
            // The tagged index alone overflows this window: full when the
            // tagged index holds more than the window consumes.
            val fullPage = taggedTotal > offset + taggedBooks.size
            return SourcePage(
                books = taggedBooks,
                fullPage = fullPage && !taggedCountFailed,
                partial = taggedCountFailed,
                nextCursor = if (fullPage && !taggedCountFailed) (page + 1).toString() else null,
            )
        }

        val restOffset = maxOf(0, offset - taggedTotal)
        val slack = restOffset % pageSize
        // H29 (F6.1): every fetch uses rows = pageSize. When the requested
        // slice spans the boundary between two source pages (constant
        // misalignment of the rest index against the merged window), page k
        // AND page k+1 are fetched and the window sliced out - never rows
        // beyond the page size. Failures propagate (F5.0).
        val restQuery = InternetArchiveQuery.buildWithExtras(
            collections, term, langClause, InternetArchiveQuery.audiobookRestExclusions(audioType),
        )
        val (firstDocs, restTotal) = fetchDocsResult(
            restQuery,
            restOffset / pageSize,
            pageSize,
            emptyList(),
        )
        val restDocs = if (slack + need > pageSize && firstDocs.size >= pageSize) {
            // The window crosses into the next source page (a short page
            // means the index is exhausted - nothing to fetch).
            fetchDocsResult(
                restQuery,
                restOffset / pageSize + 1,
                pageSize,
                emptyList(),
            ).first
        } else {
            emptyList()
        }
        val restBooks = (firstDocs + restDocs)
            .drop(slack)
            .take(need)
            .map { it.toBook() }
        val mergedTotal = taggedTotal + restTotal
        val fullPage = mergedTotal > offset + taggedBooks.size + restBooks.size
        return SourcePage(
            books = taggedBooks + restBooks,
            fullPage = fullPage && !taggedCountFailed,
            partial = taggedCountFailed,
            nextCursor = if (fullPage && !taggedCountFailed) (page + 1).toString() else null,
        )
    }

    override suspend fun getBookDetails(bookId: String, source: BookSource): BookDetails {
        require(source == BookSource.INTERNET_ARCHIVE) { "InternetArchiveBookRepository cannot load $source" }
        // M8: a blank identifier can never resolve to an item - a not-found
        // error, not a network round-trip with an empty path segment.
        if (bookId.isBlank()) throw InternetArchiveBookNotfoundException(bookId)

        // No offline CACHE fallback here (review remediation plan F2.2, A28):
        // the router owns the cached fallback (an IOException with nothing
        // cached propagates as THAT IOException - review round 3, m2). F6's
        // rules stay in the repository: offline (no request attempted) is an
        // OfflineException, a metadata 404 is a definite miss and maps to
        // InternetArchiveBookNotfoundException; every other error propagates.
        // Cache the successful fetch and return the persisted rows (F1.3):
        // user-owned fields, download state and local paths survive.
        if (!networkMonitor.isCurrentlyOnline()) {
            throw org.readaloud.app.domain.model.OfflineException()
        }
        val details = try {
            api.metadata(bookId).toBookDetails(bookId)
        } catch (e: retrofit2.HttpException) {
            if (e.code() == 404) throw InternetArchiveBookNotfoundException(bookId)
            throw e
        }
        return bookCache.cache(details.book, details.chapters)
    }

    override suspend fun getNewReleases(
        source: BookSource,
        page: Int,
        languageOverride: List<String>?,
    ): SourcePage {
        require(source == BookSource.INTERNET_ARCHIVE) { "InternetArchiveBookRepository cannot list $source releases" }
        if (!networkMonitor.isCurrentlyOnline()) {
            // Review remediation F5.0: offline without a cache is an offline
            // error, never an empty page.
            throw org.readaloud.app.domain.model.OfflineException()
        }
        val collections = approvedCollections
        if (collections.isEmpty()) {
            // Documented rights stance (empty manifest approves nothing).
            return SourcePage(books = emptyList())
        }
        // Review round 2, major 4 (H30): browse honours the language override
        // exactly like search - null = stored preference, empty = all.
        val langs = languageOverride
            ?: settingsRepository.settings.first().preferredLanguages
        val q = InternetArchiveQuery.build(
            collections,
            null,
            langs,
        )
        val (docs, numFound) = api.advancedSearch(
            query = q,
            fields = SEARCH_FIELDS,
            rows = PAGE_SIZE,
            page = page + 1,
            sort = listOf("publicdate desc"),
        ).response.let { it.docs to it.numFound }
        val books = docs.map { it.toBook() }
        val fullPage = numFound > page * PAGE_SIZE + books.size
        return SourcePage(
            books = books,
            fullPage = fullPage,
            nextCursor = if (fullPage) (page + 1).toString() else null,
        )
    }

    // --- Bookmarks and cache live in the shared Room tables (source-agnostic). ---

    override fun getBookmarks(): Flow<List<Book>> =
        bookDao.observeBookmarks().map { entities -> entities.map { it.toDomain() } }

    override suspend fun setBookmarked(book: Book, bookmarked: Boolean) {
        // Ensure the row exists; INSERT OR IGNORE keeps an already-cached book's state.
        bookDao.insertOrIgnore(book.toEntity())
        bookDao.setBookmarked(book.id, book.source.name, bookmarked)
    }

    override suspend fun getCachedBook(bookId: String, source: BookSource): Book? =
        bookDao.getById(bookId, source.name)?.toDomain()

    override suspend fun getCachedDetails(bookId: String, source: BookSource): BookDetails? {
        val book = bookDao.getById(bookId, source.name)?.toDomain() ?: return null
        val chapters = chapterDao.getVisibleChapters(bookId, source.name).map { it.toDomain() } // visible only: stale kept rows excluded (findings 5/6)
        return BookDetails(book = book, chapters = chapters)
    }

    private companion object {
        const val MANIFEST_ASSET = "eligibility-manifest.json"
        const val PAGE_SIZE = 20
        // publicdate drives Book.addedAt (F6.7) and F8.4's updates scanning:
        // without it advancedsearch never returns the field.
        val SEARCH_FIELDS = listOf("identifier", "title", "creator", "language", "year", "publicdate")
    }
}