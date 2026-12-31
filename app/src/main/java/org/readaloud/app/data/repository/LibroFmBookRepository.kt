// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import java.io.IOException
import java.time.Instant
import java.time.format.DateTimeParseException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import org.readaloud.app.data.local.BookCache
import org.readaloud.app.data.local.CachedPageEnvelope
import org.readaloud.app.data.local.db.dao.BookDao
import org.readaloud.app.data.local.db.dao.ChapterDao
import org.readaloud.app.data.local.db.dao.SearchCacheDao
import org.readaloud.app.data.local.db.entity.SearchCacheEntity
import org.readaloud.app.data.local.toDomain
import org.readaloud.app.data.local.toEntity
import org.readaloud.app.data.remote.librofm.LibroFmApi
import org.readaloud.app.data.remote.librofm.LibroFmHttpClient
import org.readaloud.app.data.remote.librofm.LibroFmPlayback
import org.readaloud.app.data.remote.librofm.dto.LibroFmAudiobook
import org.readaloud.app.data.remote.librofm.dto.LibroFmDetailsData
import org.readaloud.app.data.remote.librofm.dto.LibroFmPurchaseInfo
import org.readaloud.app.data.remote.librofm.dto.LibroFmSearchCard
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.Chapter
import org.readaloud.app.domain.model.NarrationType
import org.readaloud.app.domain.model.SearchQuery
import org.readaloud.app.domain.model.SourcePage
import org.readaloud.app.domain.model.SourceReview
import org.readaloud.app.domain.repository.BookRepository

/**
 * The libro.fm delegate - anonymous tier (LIBROFM provider design 5-6/8,
 * plan L1.6). The owned tier (auth, library, manifest, whole-book download,
 * copy) is gated on the L0.4 entitlement captures and lands in L2/L3.
 *
 * Honesty rules (mirroring the Yandex/Knigavuhe contracts):
 * - Search pagination follows the L0-pinned contract: pages are 1-based on
 *   the wire (`apiPage = query.page + 1`; the server clamps 0 to the first
 *   page - verified), the observed page size is 24, a page is full when the
 *   raw count reaches 24, exhaustion is `apiPage >= total_pages`, and an
 *   out-of-range page is the honest empty page (never an error, never a
 *   fabricated continuation).
 * - Results cache per query within [CACHE_TTL_MS]; a failed fetch throws
 *   [LibroFmUnavailableException] - a failure is never cached as an empty
 *   page (F5.0).
 * - Details map the fresh tier (owned/forSale/requiresDrm/price/rank/
 *   reviews/sample) on EVERY load - entitlement metadata is never persisted
 *   as truth (design 6). Unowned books carry NO chapter rows (design 2.6:
 *   the manifest is 401-gated; the count travels in `BookDetails.trackCount`)
 *   and the write is `cacheMetadataOnly` - chapter rows exist only while
 *   their local audio does (the row-existence invariant, design 6).
 * - Deep links are browser-only (L0: 200 with a browser UA, 403 with the
 *   app UA) - `Book.url` is handed to the browser, never fetched here.
 * - Failures raise [LibroFmUnavailableException]: the federation reports the
 *   source, other sources survive; the detail screen offers the cached
 *   deep-link fallback.
 */
@Singleton
class LibroFmBookRepository @Inject constructor(
    private val api: LibroFmApi,
    private val json: Json,
    private val bookDao: BookDao,
    private val chapterDao: ChapterDao,
    private val searchCacheDao: SearchCacheDao,
    private val bookCache: BookCache,
    private val authManager: org.readaloud.app.data.remote.librofm.LibroFmAuthManager,
    private val bootstrap: org.readaloud.app.data.remote.librofm.LibroFmSessionBootstrap,
) : BookRepository {

    class LibroFmUnavailableException(message: String) : IOException(message)

    /**
     * The session exists but the API rejected the bearer (401 - L0.4-verified
     * shape): the ladder renders the session-expired row and the auth state
     * flips to Expired (design 9) - never a generic error.
     */
    class LibroFmSessionExpiredException(message: String) : IOException(message)

    override suspend fun search(query: SearchQuery): SourcePage {
        require(query.source == BookSource.LIBRO_FM) {
            "LibroFmBookRepository cannot search ${query.source}"
        }
        val apiPage = query.page + 1
        val cacheKey = cacheKey(query)
        (if (query.useQueryCache) searchCacheDao.getAny(cacheKey) else null)?.let { cached ->
            if (cached.cachedAt >= System.currentTimeMillis() - CACHE_TTL_MS) {
                val envelope = CachedPageEnvelope.decodeOrNull(json, cached.resultsJson)
                if (envelope != null) return SourcePage(
                    books = envelope.books,
                    fullPage = envelope.fullPage,
                    nextCursor = envelope.nextCursor,
                    fromCache = true,
                )
            }
        }
        val response = try {
            api.search(query.query, apiPage)
        } catch (e: LibroFmHttpClient.LibroFmException) {
            throw LibroFmUnavailableException("libro.fm search failed: ${e.message}")
        }
        val collection = response.audiobookCollection
            ?: throw LibroFmUnavailableException("Malformed libro.fm search: no collection")
        val books = collection.audiobooks.map { it.toBook() }
        val rawCount = collection.audiobooks.size
        val totalPages = collection.totalPages ?: apiPage
        // fullPage = the RAW page was full (24); continuation exists while
        // the next API page is within total_pages. Both travel to the
        // federation: fullPage says "the screen is full", nextCursor feeds
        // the next zero-based query.page (design 8).
        val fullPage = rawCount > 0 && rawCount >= PAGE_SIZE
        val hasNext = apiPage < totalPages
        val nextCursor = if (hasNext) (query.page + 1).toString() else null
        if (query.useQueryCache) searchCacheDao.upsert(
            SearchCacheEntity(
                key = cacheKey,
                source = BookSource.LIBRO_FM.name,
                query = query.query,
                resultsJson = CachedPageEnvelope.encode(json, books, fullPage = fullPage, nextCursor = nextCursor),
                cachedAt = System.currentTimeMillis(),
            ),
        )
        return SourcePage(books = books, fullPage = fullPage, nextCursor = nextCursor)
    }

    override suspend fun getBookDetails(bookId: String, source: BookSource): BookDetails {
        require(source == BookSource.LIBRO_FM) {
            "LibroFmBookRepository cannot load $source books"
        }
        // The owned tier (plan L2.4): restore the session first (a
        // cold-started process cannot rely on a settings screen having run),
        // then fetch details with whatever credential exists.
        bootstrap.awaitReady()
        val bearer = authManager.bearerToken()
        val response = try {
            api.audiobookDetails(bookId, bearerToken = bearer)
        } catch (e: LibroFmHttpClient.LibroFmUnauthorizedException) {
            authManager.markExpired()
            throw LibroFmSessionExpiredException("libro.fm session expired for $bookId: ${e.message}")
        } catch (e: LibroFmHttpClient.LibroFmException) {
            throw LibroFmUnavailableException("libro.fm details failed for $bookId: ${e.message}")
        }
        val data = response.data
            ?: throw LibroFmUnavailableException("Malformed libro.fm details for $bookId: no data")
        val audiobook = data.audiobook
            ?: throw LibroFmUnavailableException("Malformed libro.fm details for $bookId: no audiobook")
        val purchase = data.purchaseInfo ?: LibroFmPurchaseInfo()
        val book = audiobook.toBook()
        // Metadata-only write (design 6/9): chapter rows are NEVER written for
        // an unowned/anonymous load - the row-existence invariant. The read-
        // back returns whatever persisted rows exist (empty pre-download; a
        // previously owned download keeps playing - durable ownership).
        val persisted = bookCache.cacheMetadataOnly(book)
        val info = audiobook.audiobookInfo
        val requiresDrm = purchase.requiresDrm ?: false
        val baseCarriers = persisted.copy(
            sampleUrl = data.sampleUrl,
            // Only confirmed library membership and a fetched manifest unlock a download.
            owned = false,
            forSale = purchase.forSale ?: false,
            requiresDrm = requiresDrm,
            priceText = purchase.price?.let { "$${"%.2f".format(it)}" },
            rankText = rankLine(purchase),
            reviews = audiobook.recommendations.mapNotNull { r ->
                val text = r.review?.let { stripHtml(it) }?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val reviewer = r.reviewer?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                SourceReview(
                    reviewer = reviewer,
                    org = r.org,
                    orgLogoUrl = r.orgLogoUrl,
                    text = text,
                )
            },
            trackCount = info?.trackCount,
            downloadSizeBytes = info?.sizeBytes, // L2.4: replaced by the manifest's sum(parts)
            tracksStale = false,
        )
        // The entitlement/DRM gate (design 7, P8): the manifest is fetched
        // only for owned, non-DRM titles with a live session. Everything
        // else is the anonymous/sample tier - the session-expired and
        // unowned ladders are states, not errors.
        if (bearer == null || requiresDrm) return baseCarriers
        val owned = try {
            ownedIsbns(bearer).contains(audiobook.isbn)
        } catch (e: LibroFmSessionExpiredException) {
            throw e // the session-expired ladder (design 9)
        } catch (e: LibroFmUnavailableException) {
            false // a library failure degrades honestly to the anonymous tier
        }
        if (!owned) return baseCarriers
        return ownedDetails(bookId, bearer, data, baseCarriers)
    }

    /**
     * The owned tier (design 6/9): fetch the manifest and return the
     * ephemeral track list for an un-downloaded book, or the PERSISTED
     * downloaded rows when they exist - a fresh manifest response must never
     * bypass the read-back and lose `localPath` (the plan review's blocker).
     * Staleness is DERIVED per load (manifest track set vs persisted rows).
     */
    private suspend fun ownedDetails(
        bookId: String,
        bearer: String,
        data: LibroFmDetailsData,
        base: BookDetails,
    ): BookDetails {
        val manifest = try {
            val raw = api.downloadManifest(bookId, bearer)
            json.decodeFromString(
                org.readaloud.app.data.remote.librofm.dto.LibroFmManifestResponse.serializer(),
                raw,
            )
        } catch (e: LibroFmHttpClient.LibroFmUnauthorizedException) {
            authManager.markExpired()
            throw LibroFmSessionExpiredException("libro.fm session expired for $bookId: ${e.message}")
        } catch (e: LibroFmHttpClient.LibroFmException) {
            throw LibroFmUnavailableException("libro.fm manifest failed for $bookId: ${e.message}")
        }
        // Invalid manifests degrade to the unavailable ladder (design 6):
        // duplicate or missing numbers would collide on the Room PK and are
        // never written.
        val numbers = manifest.tracks.map { it.number }
        if (numbers.size != numbers.distinct().size || numbers.any { it <= 0 }) {
            throw LibroFmUnavailableException("Invalid libro.fm manifest for $bookId: track numbers")
        }
        val persistedRows = chapterDao.getVisibleChapters(bookId, BookSource.LIBRO_FM.name)
        val persisted = persistedRows.map { it.toDomain() }
        val downloaded = persisted.filter { LibroFmPlayback.isPlayable(it) }
        // The library membership is the owned oracle (design 6): the catalog
        // payload's purchase_info.owned=false must not leak into the owned
        // result - override it here.
        val carriers = base.copy(
            owned = true,
            downloadSizeBytes = manifest.parts.sumOf { it.sizeBytes ?: 0L }.takeIf { it > 0 },
        )
        if (downloaded.isNotEmpty()) {
            // Downloaded state wins (the read-back contract): the persisted
            // rows keep their localPath; staleness is derived per load.
            val stale = isStale(manifest, persisted)
            return carriers.copy(chapters = persisted, tracksStale = stale)
        }
        // Un-downloaded: the EPHEMERAL manifest track list (design 6 - no
        // Room rows until their audio exists). durationMs from the manifest
        // where present; localPath null = the playability predicate excludes
        // them everywhere.
        val ephemeral = manifest.tracks
            .sortedBy { it.number }
            .map { track ->
                Chapter(
                    id = "librofm-$bookId-t${track.number}",
                    bookId = bookId,
                    bookSource = BookSource.LIBRO_FM,
                    position = track.number,
                    title = track.chapterTitle?.takeIf { it.isNotBlank() }
                        ?: "Chapter ${track.number}",
                    audioUrl = "", // local-only sentinel (design 6)
                    durationMs = track.lengthMsec ?: track.lengthSec?.times(1000),
                )
            }
        return carriers.copy(chapters = ephemeral)
    }

    /** Derived staleness (design 3): the persisted chapter set vs the
     *  manifest's - ids (positions), count and durations. No fingerprint
     *  storage; a changed manifest simply derives true. */
    private fun isStale(
        manifest: org.readaloud.app.data.remote.librofm.dto.LibroFmManifestResponse,
        persisted: List<org.readaloud.app.domain.model.Chapter>,
    ): Boolean {
        if (manifest.tracks.size != persisted.size) return true
        val byNumber = persisted.associateBy { it.position }
        return manifest.tracks.any { track ->
            val row = byNumber[track.number] ?: return true
            val manifestMs = track.lengthMsec ?: track.lengthSec?.times(1000)
            manifestMs != null && row.durationMs != null && manifestMs != row.durationMs
        }
    }

    /**
     * The owned-ISBN set (plan L2.4): the library is THE entitlement list -
     * `purchase_info.owned` on the catalog payload is not the oracle. Cached
     * in memory for a short TTL (request-volume posture: one library page
     * set per ~5 minutes at most).
     */
    private suspend fun ownedIsbns(bearer: String): Set<Long> {
        libraryCache?.let { (at, isbns) ->
            if (at >= System.currentTimeMillis() - LIBRARY_TTL_MS) return isbns
        }
        val isbns = mutableSetOf<Long>()
        var page = 1
        var totalPages = 1
        while (page <= totalPages && page <= 20) {
            val raw = try {
                api.library(page, bearer)
            } catch (e: LibroFmHttpClient.LibroFmUnauthorizedException) {
                authManager.markExpired()
                throw LibroFmSessionExpiredException("libro.fm session expired (library): ${e.message}")
            } catch (e: LibroFmHttpClient.LibroFmException) {
                throw LibroFmUnavailableException("libro.fm library failed: ${e.message}")
            }
            val payload = try {
                json.decodeFromString(
                    org.readaloud.app.data.remote.librofm.dto.LibroFmLibraryResponse.serializer(),
                    raw,
                )
            } catch (e: Exception) {
                    throw LibroFmUnavailableException("Malformed libro.fm library: ${e.message}")
            }
            payload.audiobooks.forEach { entry -> entry.isbn?.let { isbns.add(it) } }
            totalPages = payload.totalPages ?: page
            page++
            timeSleep()
        }
        libraryCache = System.currentTimeMillis() to isbns
        return isbns
    }

    private var libraryCache: Pair<Long, Set<Long>>? = null

    /** Test hook: drop the owned-ISBN cache (the transition tests simulate a
     *  revocation immediately; production expires via the 5-minute TTL). */
    internal fun clearOwnedLibraryCache() {
        libraryCache = null
    }

    private suspend fun timeSleep() =
        kotlinx.coroutines.delay(200) // polite pacing between library pages

    /**
     * The honest empty page (design 8): the new-releases playlist id is
     * unpinned until the L0.4 account captures pin it; the shelf collapses
     * gracefully (the Yandex precedent) - never a fabricated list.
     */
    override suspend fun getNewReleases(
        source: BookSource,
        page: Int,
        languageOverride: List<String>?,
    ): SourcePage {
        require(source == BookSource.LIBRO_FM) {
            "LibroFmBookRepository cannot list $source releases"
        }
        return SourcePage(books = emptyList())
    }

    override fun getBookmarks(): Flow<List<Book>> =
        bookDao.observeBookmarks().map { entities -> entities.map { it.toDomain() } }

    override suspend fun setBookmarked(book: Book, bookmarked: Boolean) {
        bookDao.insertOrIgnore(book.toEntity())
        bookDao.setBookmarked(book.id, book.source.name, bookmarked)
    }

    override suspend fun getCachedBook(bookId: String, source: BookSource): Book? =
        bookDao.getById(bookId, source.name)?.toDomain()

    override suspend fun getCachedDetails(bookId: String, source: BookSource): BookDetails? {
        val book = bookDao.getById(bookId, source.name)?.toDomain() ?: return null
        val chapters = chapterDao.getVisibleChapters(bookId, source.name).map { it.toDomain() }
        return BookDetails(book = book, chapters = chapters)
    }

    // --- mappers ---

    /** Search card -> Book (lean: cards carry no duration/genre/language). */
    private fun LibroFmSearchCard.toBook(): Book = Book(
        id = isbn.toString(),
        source = BookSource.LIBRO_FM,
        title = title,
        author = authors.joinToString(", "),
        coverUrl = coverUrl?.absolutise(),
        narrator = audiobookInfo?.narrators?.joinToString(", ")?.takeIf { it.isNotBlank() },
        url = deepLink(isbn),
    )

    /** Details -> Book (design 6 mapping, fixture-asserted in the tests). */
    private fun LibroFmAudiobook.toBook(): Book {
        val info = audiobookInfo
        return Book(
            id = isbn.toString(),
            source = BookSource.LIBRO_FM,
            title = subtitle?.let { "$title: $it" } ?: title,
            author = authors.joinToString(", "),
            genre = genres.firstOrNull()?.name,
            genres = genres.map { it.name },
            description = description?.let { stripHtml(it) }?.takeIf { it.isNotBlank() },
            coverUrl = coverUrl?.absolutise(),
            durationMs = info?.duration?.takeIf { it > 0 }?.times(1000),
            url = deepLink(isbn),
            narrator = info?.narrators?.joinToString(", ")?.takeIf { it.isNotBlank() },
            narrationType = info?.aiNarrated?.let { if (it) NarrationType.SYNTHETIC else NarrationType.HUMAN }
                ?: NarrationType.UNKNOWN,
            language = info?.audioLanguage?.let { iso6392to1(it) },
            languageNative = info?.audioLanguageDisplay,
            seriesName = series,
            // No series id in the payload (design 6) - display + future matching only.
            seriesId = null,
            seriesPosition = seriesNum?.toString(),
            releaseDate = publicationDate?.parsedEpochMs(),
        )
    }

    /** The merchandising rank line (design 3): genre rank first, bestseller
     *  fallback. Composed in English - the underlying data is English
     *  bookseller metadata; a localised template is noted as small debt. */
    private fun rankLine(purchase: LibroFmPurchaseInfo): String? {
        val genre = purchase.bestGenreRank
        if (genre?.rank != null && !genre.name.isNullOrBlank()) {
            return "Ranked #${genre.rank} in ${genre.name}"
        }
        return purchase.bestsellerRank?.let { "Bestseller rank #$it" }
    }

    private fun deepLink(isbn: Long): String = "${api.baseUrl}/audiobooks/$isbn"

    private fun String.absolutise(): String =
        if (startsWith("//")) "https:$this" else this

    private fun String.parsedEpochMs(): Long? = try {
        Instant.parse(this).toEpochMilli()
    } catch (_: DateTimeParseException) {
        null
    }

    /** Strips the inline HTML the payload carries (descriptions, reviews). */
    private fun stripHtml(html: String): String = html
        .replace(Regex("<br\\s*/?>"), "\n")
        .replace(Regex("</p>"), "\n\n")
        .replace(Regex("<[^>]*>"), "")
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace(Regex("\n{3,}"), "\n\n")
        .trim()

    private fun cacheKey(query: SearchQuery): String =
        "${query.source.name}:${query.query}:${query.genre ?: "-"}:${query.page}"

    private companion object {
        /** L0-observed search page size ("dune": 24/38; "love": 24/367). */
        const val PAGE_SIZE = 24
        const val CACHE_TTL_MS = 60L * 60L * 1000L // 1 hour (akniga/Knigavuhe/Yandex parity)
        /** The owned-ISBN cache window (request-volume posture): one library
         *  page set per ~5 minutes at most, per detail load. */
        const val LIBRARY_TTL_MS = 5L * 60L * 1000L

        /** ISO 639-2 -> 639-1 normalisation for the corpus (L0: `eng` only so
         *  far); unknown codes stay unmapped (language=null, honest). */
        val ISO6392_TO_1 = mapOf(
            "eng" to "en", "ger" to "de", "fre" to "fr", "fra" to "fr",
            "spa" to "es", "ita" to "it", "rus" to "ru", "jpn" to "ja",
            "kor" to "ko", "por" to "pt", "dut" to "nl", "swe" to "sv",
            "dan" to "da", "nor" to "no", "pol" to "pl",
        )

        fun iso6392to1(code: String): String? = ISO6392_TO_1[code] ?: code.takeIf { it.length == 2 }
    }
}
