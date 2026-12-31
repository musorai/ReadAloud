// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first
import org.readaloud.app.data.local.db.dao.BookDao
import org.readaloud.app.data.remote.abs.AbsClient
import org.readaloud.app.data.remote.abs.AbsConnectionManager
import org.readaloud.app.data.remote.abs.AbsEntityMapper
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.EntityBooksPage
import org.readaloud.app.domain.model.EntityPageKind
import org.readaloud.app.domain.model.EntityRefTarget
import org.readaloud.app.domain.model.EntitySearchFailure
import org.readaloud.app.domain.model.EntitySearchResults
import org.readaloud.app.domain.model.SourceCapabilityRegistry
import org.readaloud.app.domain.repository.EntitySearchRepository
import org.readaloud.app.domain.repository.SettingsRepository
import org.readaloud.app.util.catching

/**
 * Entity search over the sources that support it. Today that is the user's
 * Audiobookshelf server (verified reuse surface, plan Task 10.7): the search
 * envelope's entity groups map to provider-scoped refs, and entity pages read
 * through the server's items filter (filter=authors.<id> & friends). A failing
 * source is recorded in [EntitySearchResults.failures]; other sources survive.
 */
/**
 * Per-source entity dispatch (review finding 7): the ABS behaviour stays
 * here; Knigavuhe routes through [KnigavuheEntityHandler]. A source's
 * queries never reach another source's code path - the dispatch is explicit,
 * not capability-driven guesswork.
 */
@Singleton
class EntitySearchRepositoryImpl @Inject constructor(
    private val client: AbsClient,
    private val connectionManager: AbsConnectionManager,
    private val settingsRepository: SettingsRepository,
    private val knigavuheHandler: KnigavuheEntityHandler,
    private val aknigaScraper: org.readaloud.app.data.remote.akniga.AknigaScraper,
    private val bookDao: BookDao? = null,
) : EntitySearchRepository {

    override fun supports(source: BookSource): Boolean =
        SourceCapabilityRegistry.of(source).supportsEntitySearch

    override suspend fun search(query: String, source: BookSource): EntitySearchResults {
        if (!supports(source)) return EntitySearchResults()
        if (source == BookSource.KNIGAVUHE) {
            return catching { knigavuheHandler.search(query) }.fold(
                onSuccess = { it },
                onFailure = {
                    EntitySearchResults(
                        failures = listOf(EntitySearchFailure(source, it.message ?: "Search failed")),
                    )
                },
            )
        }
        return catching {
            val libraryId = effectiveLibraryId() ?: return EntitySearchResults(
                failures = listOf(EntitySearchFailure(source, "No library selected")),
            )
            AbsEntityMapper.searchResults(client.search(libraryId, query))
        }.fold(
            onSuccess = { it },
            onFailure = { EntitySearchResults(failures = listOf(EntitySearchFailure(source, it.message ?: "Search failed"))) },
        )
    }

    override suspend fun booksFor(target: EntityRefTarget): EntityBooksPage = booksPage(target, 0)

    override suspend fun booksFor(target: EntityRefTarget, page: Int): EntityBooksPage {
        require(target.source == BookSource.ABS_SERVER && target.kind == EntityPageKind.SERIES && page > 0)
        return booksPage(target, page)
    }

    private suspend fun booksPage(target: EntityRefTarget, page: Int): EntityBooksPage {
        // K3: akniga SERIES listings are gated separately (review finding 7's
        // posture: akniga's supportsEntitySearch stays false - flipping it
        // would enable the entity fan-out K3 does not implement, and the
        // dispatch above would misroute). Only the series listing is read.
        // F5 review fix 4: failures THROW - the old swallowing turned a dead
        // page into "no books", which reads as an empty series.
        if (target.source == BookSource.AKNINGA && target.kind == EntityPageKind.SERIES) {
            return EntityBooksPage(books = withPublicWorkKeys(aknigaSeriesBooks(target), target.source))
        }
        if (!supports(target.source)) return org.readaloud.app.domain.model.EntityBooksPage()
        if (target.source == BookSource.KNIGAVUHE) {
            val result = knigavuheHandler.booksFor(target)
            return if (target.kind == EntityPageKind.SERIES) {
                result.copy(books = withPublicWorkKeys(result.books, target.source))
            } else result
        }
        val filter = when (target.kind) {
            // The server filter uses the dot syntax; F3.5 encodes the VALUE
            // (base64 then URL) inside AbsClient.items — this call site keeps
            // passing the raw `group.value` pair.
            EntityPageKind.AUTHOR -> "authors.${target.id}"
            EntityPageKind.SERIES -> "series.${target.id}"
            EntityPageKind.NARRATOR -> "narrators.${target.name}"
            EntityPageKind.GENRE -> "genres.${target.name}"
        }
        val libraryId = effectiveLibraryId()
            ?: throw IllegalStateException("No library selected")
        // Series membership orders by the server's CAST(sequence) ordering;
        // everything else lists by recency.
        val sort = if (target.kind == EntityPageKind.SERIES) "sequence" else "addedAt"
        val response = client.items(libraryId, page, PAGE_SIZE, sort, sortDesc = false, filter)
        check(page == 0 || response.page == page) { "Unexpected Audiobookshelf series page" }
        val pageSize = response.limit.takeIf { it > 0 } ?: PAGE_SIZE
        val consumed = page.toLong() * pageSize + response.results.size
        val hasMore = target.kind == EntityPageKind.SERIES && response.results.isNotEmpty() && consumed < response.total
        return EntityBooksPage(
            nextPage = (page + 1).takeIf { hasMore },
            incomplete = response.results.isEmpty() && consumed < response.total,
            books = response.results.map { item ->
                val meta = item.media?.metadata ?: item.mediaMetadata
                // For series pages the membership label matters: carry the
                // book's own series link verbatim (fractional/unknown stay
                // as the provider gives them; nothing is coerced).
                val seriesLink = if (target.kind == EntityPageKind.SERIES) {
                    meta?.series?.firstOrNull { it.id == target.id }
                } else {
                    meta?.series?.firstOrNull()
                }
                Book(
                    id = item.id,
                    source = target.source,
                    title = meta?.title ?: item.id,
                    author = meta?.authorName.orEmpty(),
                    coverUrl = client.coverUrl(item.id),
                    seriesName = seriesLink?.name ?: if (target.kind == EntityPageKind.SERIES) target.name else null,
                    seriesId = seriesLink?.id ?: target.id.takeIf { target.kind == EntityPageKind.SERIES },
                    seriesPosition = seriesLink?.sequence,
                )
            },
        )
    }

    override suspend fun genreSuggestions(source: BookSource): List<String> = when (source) {
        BookSource.LIBRIVOX -> org.readaloud.app.domain.model.CatalogGenres.LIBRIVOX_VERIFIED
        // The site's own section slugs are its filter vocabulary; the federated
        // genre mode routes a section only to sources that carry it.
        BookSource.AKNINGA ->
            org.readaloud.app.domain.model.CatalogGenres.AKNINGA_SECTIONS.map { it.first }
        BookSource.ABS_SERVER -> {
            val libraryId = effectiveLibraryId() ?: return emptyList()
            catching { client.filterData(libraryId).genres }.getOrDefault(emptyList())
        }
        // Knigavuhe: the static vocabulary (review finding 13). The SLUG is
        // the canonical routing token across lane, chips, vocabulary and
        // query; routing stays string-exact (one token form everywhere).
        BookSource.KNIGAVUHE ->
            org.readaloud.app.domain.model.CatalogGenres.KNIGAVUHE_GENRES.map { it.first }
        // Yandex Books: no genre routing vocabulary for iteration 1 - the
        // whitelisted showcase queries are unresolved (Y0 items 4/8), so the
        // lane hides rather than inventing one. Explicit branch (plan Y1.1):
        // the `else` below must never silently stand in for a decided case.
        BookSource.YANDEX_BOOKS -> emptyList()
        // libro.fm: genre browse is deferred (design 8/10 - the curated
        // playlist mapping is unpinned). Explicit branch (plan L1.1): the
        // `else` below must never silently stand in for a decided case.
        BookSource.LITRES -> emptyList()
        // Litres: genre lanes are deferred (design 8 - the genre tree is a
        // display vocabulary until a verified lane query lands). Explicit
        // branch (plan LI1.1): the `else` below must never silently stand in.
        BookSource.LIBRO_FM -> emptyList()
        BookSource.YOUTUBE -> emptyList() // supportsEntitySearch=false; explicit branch (never route to ABS)
        // No genre vocabulary: the lane hides rather than inventing one.
        else -> emptyList()
    }

    /**
     * Akniga series listing (K3): the public series page, mapped to books.
     * Positions stay null: the site gives no position labels on these pages
     * (verified; and review remediation F5.1 keeps `span.number` out of the
     * picture until a recorded multi-volume fixture proves it is a position).
     */
    private suspend fun aknigaSeriesBooks(target: EntityRefTarget): List<Book> {
        val page = aknigaScraper.seriesList(target.id.ifBlank { target.name }) ?: return emptyList()
        return page.books.map { book ->
            Book(
                id = book.id,
                source = BookSource.AKNINGA,
                title = book.title,
                author = book.author.orEmpty(),
                url = book.url,
                language = "ru",
                languageNative = "Русский",
                seriesName = page.name,
                seriesId = target.id,
                seriesPosition = book.positionLabel,
            )
        }
    }

    private suspend fun withPublicWorkKeys(books: List<Book>, source: BookSource): List<Book> {
        val dao = bookDao ?: return books
        val publicKeys = books.map(Book::id).chunked(500)
            .flatMap { ids -> dao.getByIds(ids, source.name) }.associate { it.id to it.workKey }
        return books.map { book -> book.copy(workKey = book.workKey ?: publicKeys[book.id]) }
    }

    private suspend fun effectiveLibraryId(): String? {
        val stored = settingsRepository.settings.first().absLibraryId
        if (stored.isNotBlank()) return stored
        connectionManager.state.value.libraries.firstOrNull { it.id.isNotBlank() }?.let { return it.id }
        connectionManager.refreshLibraries()
        return connectionManager.state.value.libraries.firstOrNull { it.id.isNotBlank() }?.id
            ?: settingsRepository.settings.first().absLibraryId.ifBlank { null }
    }

    private companion object {
        const val PAGE_SIZE = 50
    }
}