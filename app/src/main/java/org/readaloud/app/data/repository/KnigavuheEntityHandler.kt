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
 * Entity pages read the author/narrator/genre/series listing pages, which
 * share the card structure; series pages carry the verbatim position labels.
 *
 * This handler is the Knigavuhe branch of the per-source entity dispatch:
 * the ABS behaviour stays in [EntitySearchRepositoryImpl], and neither
 * source's queries reach the other's code path.
 */
@Singleton
class KnigavuheEntityHandler @Inject constructor(
    private val scraper: KnigavuheScraper,
) {

    suspend fun search(query: String): EntitySearchResults {
        val cards = scraper.search(query, page = 0)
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

    suspend fun booksFor(target: EntityRefTarget): List<Book> {
        val cards = when (target.kind) {
            EntityPageKind.AUTHOR -> scraper.listing("/author/${target.id}/", page = 0)
            EntityPageKind.NARRATOR -> scraper.listing("/reader/${target.id}/", page = 0)
            EntityPageKind.GENRE -> scraper.genre(target.id, page = 0)
            EntityPageKind.SERIES -> scraper.seriesCards(target.id)
        }
        return cards.map { card -> card.toBook(target) }
    }

    private fun KnigavuheSearchResult.toBook(target: EntityRefTarget): Book = Book(
        id = bookId,
        source = BookSource.KNIGAVUHE,
        title = title,
        author = author,
        genre = genre,
        narrator = narrator,
        coverUrl = coverUrl,
        description = description,
        durationMs = durationMs,
        url = url,
        language = "ru",
        languageNative = "Русский",
        seriesName = if (target.kind == EntityPageKind.SERIES) target.name
        else seriesName,
        seriesId = if (target.kind == EntityPageKind.SERIES) target.id
        else seriesId,
        // Position labels stay verbatim ("4.1." stays "4.1."); unknown stays
        // unknown (design 4: never invent an order).
        seriesPosition = serieIndexLabel,
    )
}