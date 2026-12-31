// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import javax.inject.Inject
import javax.inject.Singleton
import org.readaloud.app.data.remote.knigavuhe.KnigavuheScraper
import org.readaloud.app.data.remote.knigavuhe.KnigavuheSearchResult
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.EntityPageKind
import org.readaloud.app.domain.model.EntityRef
import org.readaloud.app.domain.model.EntityRefTarget
import org.readaloud.app.domain.model.EntitySearchResults

/**
 * Knigavuhe entity support (unified catalogue K2, review finding 7/22): the
 * site has no dedicated entity endpoint, so refs are DERIVED from search
 * result cards (author links, Цикл series links, narrator markers, genre
 * links) with slug identities and count = 0 (unknown - never invented).
 *
 * Entity PAGES (review remediation F5.4) apply exactly the search path's
 * honesty rule - the card prefilter plus playable validation within the
 * budget, through [KnigavuheBookRepository.validatedEntityEntries]: rows not
 * validated in budget are OMITTED, so an unverified book is never shown on an
 * entity page or planned as a next volume. [booksFor] PROPAGATES failures
 * (F5 review fix 4): a dead page is an error the screen names, never "no
 * books"; the underlying page state is reported by the search path's
 * SourcePage.
 *
 * Card refs ([search]) need no validation - a card's author/series links are
 * evidence in themselves - and reuse the parsed first search page from
 * [KnigavuheSearchPageMemo] when the federated text path just fetched it
 * (review remediation M13).
 *
 * This handler is the Knigavuhe branch of the per-source entity dispatch:
 * the ABS behaviour stays in [EntitySearchRepositoryImpl], and neither
 * source's queries reach the other's code path.
 */
@Singleton
class KnigavuheEntityHandler @Inject constructor(
    private val scraper: KnigavuheScraper,
    private val repository: KnigavuheBookRepository,
    private val searchPageMemo: KnigavuheSearchPageMemo,
) {

    suspend fun search(query: String): EntitySearchResults {
        val cards = searchPageMemo.get(query) ?: scraper.search(query, page = 0)
        fun refs(
            kind: EntityPageKind,
            pick: (KnigavuheSearchResult) -> Pair<String, String>?,
        ): List<EntityRef> = cards.mapNotNull { card ->
            val (id, name) = pick(card) ?: return@mapNotNull null
            if (id.isBlank() || name.isBlank()) return@mapNotNull null
            EntityRef(kind, BookSource.KNIGAVUHE, id, name, 0)
        }.distinctBy { "${it.kind.name}:${it.id}" }
        return EntitySearchResults(
            authors = refs(EntityPageKind.AUTHOR) {
                it.authorSlug?.takeIf { s -> s.isNotBlank() }?.let { s -> s to it.author }
            },
            series = refs(EntityPageKind.SERIES) {
                it.seriesId?.takeIf { s -> s.isNotBlank() }?.let { s -> s to it.seriesName.orEmpty() }
            },
            narrators = refs(EntityPageKind.NARRATOR) {
                it.narratorSlug?.takeIf { s -> s.isNotBlank() }?.let { s -> s to it.narrator.orEmpty() }
            },
            genres = refs(EntityPageKind.GENRE) {
                it.genreSlug?.takeIf { s -> s.isNotBlank() }?.let { s -> s to it.genre.orEmpty() }
            },
        )
    }

    suspend fun booksFor(target: EntityRefTarget): org.readaloud.app.domain.model.EntityBooksPage {
        val cards = when (target.kind) {
            EntityPageKind.AUTHOR -> scraper.listing("/author/${target.id}/", page = 0)
            EntityPageKind.NARRATOR -> scraper.listing("/reader/${target.id}/", page = 0)
            EntityPageKind.GENRE -> scraper.genre(target.id, page = 0)
            EntityPageKind.SERIES -> scraper.seriesCards(target.id)
        }
        // F5.4: the search path's rule - prefilter plus validation; unverified
        // rows are omitted, never mapped to books. The page's INCOMPLETE
        // verdict travels up (review round 3, m3): an unverified book is
        // omitted AND the omission is reported.
        val validated = repository.validatedEntityEntries(cards)
        return org.readaloud.app.domain.model.EntityBooksPage(
            books = validated.entries.map { (card, page) -> card.toBook(page, target) },
            incomplete = validated.incomplete,
        )
    }

    /**
     * The validated card+page pair mapped for an entity page: the page carries
     * the verified metadata, the target context (an entity page's series
     * identity) overrides the book's own series fields, and the card's
     * verbatim series position label survives (K3 ordering input).
     */
    private fun KnigavuheSearchResult.toBook(
        page: org.readaloud.app.data.remote.knigavuhe.KnigavuheBookPage,
        target: EntityRefTarget,
    ): Book = Book(
        id = bookId,
        source = BookSource.KNIGAVUHE,
        title = page.title ?: title,
        author = page.author?.takeIf { it.isNotBlank() } ?: author,
        genre = page.genre ?: genre,
        narrator = page.let { p ->
            org.readaloud.app.data.remote.knigavuhe.KnigavuheScraper.playableTracks(p.tracks)
                .firstNotNullOfOrNull { track ->
                    track.playerReaders?.split(",")?.map { it.trim() }?.firstOrNull()?.ifBlank { null }
                }
        } ?: narrator,
        coverUrl = page.coverUrl ?: coverUrl,
        description = page.description ?: description,
        durationMs = org.readaloud.app.data.remote.knigavuhe.KnigavuheScraper.playableTracks(page.tracks)
            .mapNotNull { it.durationSec?.times(1000)?.toLong() }.sum().takeIf { it > 0 },
        url = url,
        language = "ru",
        languageNative = "Русский",
        seriesName = if (target.kind == EntityPageKind.SERIES) target.name
        else (page.seriesName ?: seriesName),
        seriesId = if (target.kind == EntityPageKind.SERIES) target.id
        else (page.seriesId ?: seriesId),
        // Position labels stay verbatim ("4.1." stays "4.1."); unknown stays
        // unknown (design 4: never invent an order).
        seriesPosition = serieIndexLabel,
        addedAt = page.addedAtMs,
    )
}
