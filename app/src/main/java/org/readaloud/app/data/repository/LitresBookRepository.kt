// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import java.io.IOException
import java.time.Instant
import java.time.format.DateTimeParseException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.delay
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
import org.readaloud.app.data.remote.litres.LitresApi
import org.readaloud.app.data.remote.litres.LitresEntitlement
import org.readaloud.app.data.remote.litres.LitresHttpClient
import org.readaloud.app.data.remote.litres.dto.LitresArt
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.Chapter
import org.readaloud.app.domain.model.LanguageTags
import org.readaloud.app.domain.model.NarrationType
import org.readaloud.app.domain.model.SearchQuery
import org.readaloud.app.domain.model.SourcePage
import org.readaloud.app.domain.repository.BookRepository

/**
 * The Litres delegate - ANONYMOUS tier (LITRES_PROVIDER_DESIGN 5-6/8, plan
 * LI2). The entitled tier (session-confirmed metadata, constructed chapter
 * rows, downloads, copy) is gated on the LI0.4 entitlement captures and
 * lands in LI4/LI5.
 *
 * Honesty rules (mirroring the Yandex/librofm contracts):
 * - **Search cursor contract (plan LI2.2, the review's finding 3):** the
 *   federation's numeric continuation IS the next unread raw offset
 *   (`query.page` is an offset, not a page number); one call fetches up to
 *   [MAX_RAW_PAGES] raw pages (10 items each, LI0) collecting [SearchQuery.pageSize]
 *   AUDIO books (`art_type == 1` filter - text editions contaminate
 *   `types=1`, LI0); **all collected audio books are returned, never
 *   truncated**; `fullPage` is TRUE only when the last fetched raw page was
 *   full AND more pages remain (the continuation exists); a short raw page
 *   ends the source honestly (fullPage=false, no continuation). Litres
 *   never signals exhaustion on its own (LI0: offset 1000 still returns
 *   full pages) - the offset bound and the short-page verdict are the honest
 *   ends.
 * - Search NEVER performs per-book metadata or files fetches (plan LI2.1):
 *   cards render from the search payload alone; detail-only fields (chapter
 *   count, chapters) stay null on cards and card `durationMs` is null (LI0:
 *   cards carry no `additional_info`).
 * - **Anonymous `getBookDetails` constructs its result (design 6, the
 *   review's blocker):** fresh anonymous tier, EMPTY chapters, `trackCount`
   from the anonymous `files/grouped` listing, trial URL, price/for-sale -
   and the write is `cacheMetadataOnly`: the anonymous tier persists NO
   chapter rows (their cookie-gated URLs would be dead weight), and the
   read-back is never returned as if it were the fresh result.
 * - The **rating overlay** (review finding 15): `BookEntity` has no rating
   columns, so the fresh rating values are copied onto the cache read-back -
   cached/offline reads render null.
 * - Failures raise [LitresBookRepository.LitresUnavailableException]: the
   federation reports the source, other sources survive.
 */
@Singleton
class LitresBookRepository @Inject constructor(
    private val api: LitresApi,
    private val json: Json,
    private val bookDao: BookDao,
    private val chapterDao: ChapterDao,
    private val searchCacheDao: SearchCacheDao,
    private val bookCache: BookCache,
    private val cookieStore: org.readaloud.app.data.remote.litres.LitresCookieStore,
    private val authManager: org.readaloud.app.data.remote.litres.LitresAuthManager,
    private val bootstrap: org.readaloud.app.data.remote.litres.LitresSessionBootstrap,
) : BookRepository {

    class LitresUnavailableException(message: String) : IOException(message)

    /** The session exists but is stale/expired on an entitled flow (LI4
     *  wires the auth-manager flip; the ladder renders the re-login row). */
    class LitresSessionExpiredException(message: String) : IOException(message)

    override suspend fun search(query: SearchQuery): SourcePage {
        require(query.source == BookSource.LITRES) {
            "LitresBookRepository cannot search ${query.source}"
        }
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
        val collected = mutableListOf<Book>()
        var offset = query.page
        var lastRawFull = false
        var rawPages = 0
        while (collected.size < query.pageSize && rawPages < MAX_RAW_PAGES) {
            val (page, _) = try {
                api.search(query.query, offset)
            } catch (e: LitresHttpClient.LitresException) {
                throw LitresUnavailableException("Litres search failed at offset $offset: ${e.message}")
            }
            rawPages++
            lastRawFull = page.data.size >= RAW_PAGE_SIZE
            for (art in page.data) {
                if (art.artType != 1) continue // text editions contaminate types=1 (LI0)
                collected += art.toCardBook()
            }
            val nextRaw = api.resolveCursor(page.pagination?.nextPage)
                ?: break // not a recognized same-origin cursor: the pagination END
            offset = nextRaw.substringAfterLast("offset=").toIntOrNull()
                ?: break
            if (page.data.size < RAW_PAGE_SIZE) break // a short raw page ends the source honestly
            timePoliteness()
        }
        // The continuation is the next UNREAD raw offset (an int string - the
        // federation parses it as the next query.page; the repository treats
        // query.page as an offset verbatim). Absent when a raw page came back
        // short (the honest end).
        val nextCursor = if (lastRawFull && rawPages > 0) offset.toString() else null
        val fullPage = lastRawFull && nextCursor != null
        if (query.useQueryCache) searchCacheDao.upsert(
            SearchCacheEntity(
                key = cacheKey,
                source = BookSource.LITRES.name,
                query = query.query,
                resultsJson = CachedPageEnvelope.encode(json, collected, fullPage = fullPage, nextCursor = nextCursor),
                cachedAt = System.currentTimeMillis(),
            ),
        )
        return SourcePage(books = collected, fullPage = fullPage, nextCursor = nextCursor)
    }

    override suspend fun getBookDetails(bookId: String, source: BookSource): BookDetails {
        require(source == BookSource.LITRES) {
            "LitresBookRepository cannot load $source books"
        }
        val artId = bookId.toLongOrNull()
            ?: throw LitresUnavailableException("Malformed Litres book id $bookId")
        // The session restores first (a cold-started process cannot rely on
        // a settings screen having run - the AbsSessionBootstrap pattern).
        bootstrap.awaitReady()
        val signedIn = cookieStore.sidValue() != null
        val art = try {
            api.art(artId)
        } catch (e: LitresHttpClient.LitresException) {
            throw LitresUnavailableException("Litres details failed for $bookId: ${e.message}")
        }
        val (chapterFiles, chapterCount, trialFileId) = try {
            val groups = api.filesGrouped(artId)
            val chapters = groups.firstOrNull { it.fileType == "standard_quality_mp3" }?.files.orEmpty()
            val trial = groups.firstOrNull { it.fileType == "introductory_fragment_mp3" }?.files?.firstOrNull()?.id
            Triple(chapters, chapters.size, trial)
        } catch (e: LitresHttpClient.LitresException) {
            throw LitresUnavailableException("Litres files failed for $bookId: ${e.message}")
        }
        val book = art.toCardBook()
        val bookIsFree = art.isFree ?: false
        val isDrm = art.isDrm ?: false

        // The entitled tier (LI0.4 contract): a signed-in user's ownership
        // is verified by the LINK ENDPOINT itself - the runtime oracle (a
        // 200 means the session may stream this book's chapters; 401 means
        // unentitled and the payload carries the "fragment" hint). Free
        // books acquired at price 0 answer 200 (verified live); the probe
        // costs one request per detail load. A DRM-flagged title never
        // probes (design 3: no inline audio anywhere).
        var entitled = false
        var sessionExpired = false
        if (signedIn && !isDrm && chapterFiles.isNotEmpty()) {
            when (val st = try {
                api.chapterLinkBody(chapterFiles.first().id).let { 200 }
            } catch (e: LitresHttpClient.LitresUnauthorizedException) {
                401
            } catch (e: LitresHttpClient.LitresException) {
                null
            }) {
                200 -> entitled = true
                401 -> {
                    // Unentitled - and if the ACCOUNT itself went stale the
                    // next entitled call fails the same way; the auth manager
                    // is flipped so the accordion shows the expired state.
                    authManager.markExpired()
                    sessionExpired = authManager.state.value ==
                        org.readaloud.app.data.remote.litres.LitresAuthManager.State.Expired
                }
            }
        }

        val bookEnriched = book
        val tier = LitresEntitlement.Tier(
            entitled = entitled,
            isDrm = isDrm,
            isFree = bookIsFree,
            forSale = art.availability == 1,
            hasTrial = trialFileId != null,
        )

        // UNENTITLED / signed-out / expired: the anonymous shape - NO chapter
        // rows (their link URLs are session-bound), the count carrier, the
        // trial, the buy row. `cacheMetadataOnly`; the read-back is never
        // returned as fresh; the rating overlay rides on the fresh book.
        if (!entitled) {
            val persisted = bookCache.cacheMetadataOnly(bookEnriched)
            return persisted.copy(
                book = persisted.book.copy(
                    rating = book.rating,
                    ratingCount = book.ratingCount,
                    reviewCount = book.reviewCount,
                ),
                litresEntitled = false,
                trialUrl = if (LitresEntitlement.allowsTrial(tier)) api.trialUrl(artId) else null,
                litresIsDrm = isDrm,
                litresSessionExpired = sessionExpired,
                litresForSale = tier.forSale,
                trackCount = chapterCount.takeIf { it > 0 },
                fromCache = false,
            )
        }

        // ENTITLED: full chapter rows; `audioUrl` is the chapter-link
        // endpoint URL (design 6 rev-2) - the player's Litres media client
        // resolves it to the signed content URL per play (~19-min TTL, the
        // rotation model). Rows are cached normally (the read-back keeps
        // them); downloaded chapters keep playing from localPath.
        val chapters = chapterFiles.mapIndexed { index, f ->
            Chapter(
                id = "litres-$bookId-f${f.id}",
                bookId = bookId,
                bookSource = BookSource.LITRES,
                position = index + 1,
                title = f.filename ?: "Chapter ${index + 1}",
                audioUrl = api.chapterLinkUrl(f.id),
                durationMs = (f.seconds ?: 0).takeIf { it > 0 }?.times(1000),
            )
        }
        val persisted = bookCache.cache(bookEnriched, chapters)
        return persisted.copy(
            book = persisted.book.copy(
                rating = book.rating,
                ratingCount = book.ratingCount,
                reviewCount = book.reviewCount,
            ),
            litresEntitled = true,
            trialUrl = null,
            litresIsDrm = false,
            litresSessionExpired = false,
            litresForSale = art.availability == 1,
            trackCount = chapters.size,
            fromCache = false,
        )
    }

    /**
     * Honest empty chronological feed: Litres exposes no verified anonymous
     * chronological new-releases endpoint. Returning the popularity-sorted
     * free collection here mislabelled popular titles as releases and let
     * UpdateScanner emit false new-release follow events on popularity
     * churn. The popularity collection is served explicitly by
     * [getPopularFreeFeed]. `addedAtPrecision` stays NONE: the collection
     * payload carries no catalogue-addition dates.
     */
    override suspend fun getNewReleases(
        source: BookSource,
        page: Int,
        languageOverride: List<String>?,
    ): SourcePage {
        require(source == BookSource.LITRES) {
            "LitresBookRepository cannot list $source releases"
        }
        return SourcePage(books = emptyList(), fullPage = false, nextCursor = null)
    }

    /**
     * Litres' own free-audiobook collection ("besplatnie-knigi", LI0.4
     * addendum): anonymous, popularity-sorted by the provider (`o=popular`),
     * 24 raw items per page, audiobooks only (`art_type == 1`). This is a
     * popularity feed, NOT a releases feed.
     *
     * Cursor contract: [page] is a 0-based PAGE INDEX (matching the
     * federation's `usedPage`), never a raw item offset. Raw HTTP offset =
     * `page * FREE_PAGE_SIZE`. [SourcePage.nextCursor] is
     * `(page + 1).toString()` only when the raw page is full AND the API's
     * continuation resolves to a next offset; otherwise null. `fullPage`
     * remains the raw page-size verdict. A failed fetch throws
     * [LitresUnavailableException].
     */
    override suspend fun getPopularFreeFeed(source: BookSource, page: Int): SourcePage {
        require(source == BookSource.LITRES) {
            "LitresBookRepository cannot list $source popular free feed"
        }
        val offset = page * FREE_PAGE_SIZE
        val (pageData, pagination) = try {
            api.freeCollectionArts(offset)
        } catch (e: LitresHttpClient.LitresException) {
            throw LitresUnavailableException("Litres free collection failed at offset $offset: ${e.message}")
        }
        val books = pageData.data
            .filter { it.artType == 1 }
            .map { it.toCardBook() }
        val fullPage = pageData.data.size >= FREE_PAGE_SIZE
        val nextRaw = api.resolveCursor(pagination?.nextPage)
        val nextOffset = nextRaw?.substringAfterLast("offset=")?.toIntOrNull()
        val nextCursor = if (fullPage && nextOffset != null) (page + 1).toString() else null
        return SourcePage(books = books, fullPage = fullPage, nextCursor = nextCursor)
    }

    /**
     * One reviews page (LI6, design 3): moderation-removed entries dropped,
     * HTML stripped, the reviewer facts mapped onto SourceReview's defaulted
     * extensions. The cursor is the API's own `after` value verbatim (LI0:
     * the relative next_page path resolves by the /api alias rule - the
     * repository never re-joins the base path onto it).
     */
    suspend fun reviewsPage(
        bookId: String,
        afterCursor: String?,
    ): Pair<List<org.readaloud.app.domain.model.SourceReview>, String?> {
        val artId = bookId.toLongOrNull()
            ?: throw LitresUnavailableException("Malformed Litres book id $bookId")
        val (page, pagination) = try {
            api.reviews(artId, afterCursor)
        } catch (e: LitresHttpClient.LitresException) {
            throw LitresUnavailableException("Litres reviews failed for $bookId: ${e.message}")
        }
        val reviews = page.data
            .filter { it.isRemovedByModerator != true }
            .mapNotNull { r ->
                val reviewer = r.userDisplayName?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val text = r.text?.let { stripHtml(it) }?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                org.readaloud.app.domain.model.SourceReview(
                    reviewer = reviewer,
                    org = null,
                    orgLogoUrl = null,
                    text = text,
                    rating = r.itemRating,
                    likesCount = r.likesCount,
                    createdAt = r.createdAt?.parseInstant(),
                    avatarUrl = r.userAvatarUrl?.let { absolutise(it) },
                )
            }
        return reviews to pagination?.nextPage
    }

    override fun getBookmarks(): Flow<List<Book>> =
        bookDao.observeBookmarks().map { entities -> entities.map { it.toDomain() } }

    override suspend fun setBookmarked(book: Book, bookmarked: Boolean) {
        bookDao.insertOrIgnore(book.toEntity())
        bookDao.setBookmarked(book.id, book.source.name, bookmarked)
    }

    override suspend fun getCachedBook(bookId: String, source: BookSource): Book? =
        bookDao.getById(bookId, BookSource.LITRES.name)?.toDomain()

    override suspend fun getCachedDetails(bookId: String, source: BookSource): BookDetails? {
        val book = bookDao.getById(bookId, BookSource.LITRES.name)?.toDomain() ?: return null
        val chapters = chapterDao.getVisibleChapters(bookId, BookSource.LITRES.name).map { it.toDomain() }
        return BookDetails(book = book, chapters = chapters, fromCache = true)
    }

    /** The card mapping (design 6; plan LI2.1 - detail-only fields stay null). */
    internal fun LitresArt.toCardBook(): Book {
        val authors = persons.filter { it.role == "author" }.mapNotNull { it.fullName }
        val readers = persons.filter { it.role == "reader" }.mapNotNull { it.fullName }
        val series = series.firstOrNull()
        val mainGenre = genres.firstOrNull { it.isMain == true } ?: genres.firstOrNull()
        val marker = persons.any { p -> AUTO_SPEECH_MARKER in (p.fullName ?: "") }
        val score = rating?.ratedAvg?.takeIf { it > 0.0 && it <= 5.0 }
        return Book(
            id = id.toString(),
            source = BookSource.LITRES,
            title = listOfNotNull(title, subtitle?.takeIf { it.isNotBlank() }).joinToString(": "),
            author = authors.joinToString(", ").ifBlank { UNKNOWN_PERSON },
            narrator = readers.joinToString(", ").takeIf { it.isNotBlank() },
            description = htmlAnnotation?.let { stripHtml(it) }?.takeIf { it.isNotBlank() },
            coverUrl = coverUrl?.let { absolutise(it) },
            // Cards carry no chapter listing and no additional_info (LI0):
            // durationMs stays null here - it is a DETAIL-path field.
            durationMs = null,
            language = LanguageTags.normalize(languageCode)?.tag,
            languageNative = languageCode,
            narrationType = if (marker) NarrationType.SYNTHETIC else NarrationType.HUMAN,
            genres = genres.mapNotNull { it.name },
            genre = mainGenre?.name,
            seriesName = series?.name,
            // seriesId is deliberately NOT mapped (design 6): a non-null id
            // makes the detail series row clickable and SeriesDetailViewModel
            // rejects sources without entity support - a dead link until a
            // verified series listing lands.
            seriesId = null,
            seriesPosition = series?.artOrder?.toString(),
            publishedYear = dateWrittenAt?.take(ISBN_YEAR_LENGTH)?.toIntOrNull()?.takeIf { it in 1000..2999 },
            releaseDate = lastReleasedAt?.parseInstant(),
            url = url?.let { absolutise(it) },
            rating = score,
            ratingCount = if (score != null) rating?.ratedTotalCount?.takeIf { it > 0 } else null,
            // reviewCount is detail-path only until a card fixture proves it.
            reviewCount = null,
            requiresDrm = isDrm,
        )
    }

    private suspend fun timePoliteness() {
        // The courtesy gap between raw pages of one search (request-volume
        // posture, design 2.1); bounded by MAX_RAW_PAGES anyway.
        delay(RAW_PAGE_GAP_MS)
    }

    companion object {
        /** The "Литрес Авточтец" synthetic-narrator marker (design 6). */
        const val AUTO_SPEECH_MARKER = "Литрес Авточтец"
        const val UNKNOWN_PERSON = "Неизвестный автор"
        const val FREE_PAGE_SIZE = 24
        const val RAW_PAGE_SIZE = 10
        const val MAX_RAW_PAGES = 4
        const val RAW_PAGE_GAP_MS = 300L
        const val CACHE_TTL_MS = 10 * 60_000L
        const val ISBN_YEAR_LENGTH = 4

        fun cacheKey(query: SearchQuery): String = buildString {
            append(BookSource.LITRES.name)
            append(':')
            append(query.query)
            append(":page")
            append(query.page)
            append(":size")
            append(query.pageSize)
            query.genre?.let { append(":genre:").append(it) }
        }

        /** `/pub/...` relative paths live on the cv host (LI0: anonymous, Coil-safe). */
        fun absolutise(path: String): String = when {
            path.startsWith("http://") || path.startsWith("https://") -> path
            else -> "https://cv.litres.ru" + (if (path.startsWith("/")) path else "/$path")
        }

        fun formatPrice(value: Double): String =
            if (value == value.toLong().toDouble()) "${value.toLong()}" else "%.2f".format(value)

        fun stripHtml(html: String): String =
            html.replace(Regex("<[^>]*>"), " ")
                .replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&laquo;", "«")
                .replace("&raquo;", "»")
                .replace("&mdash;", "—")
                .replace(Regex("\\s+"), " ")
                .trim()

        fun String.parseInstant(): Long? = try {
            Instant.parse(this).toEpochMilli()
        } catch (e: DateTimeParseException) {
            null
        }
    }
}
