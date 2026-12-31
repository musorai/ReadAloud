// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.librivox

import org.readaloud.app.data.remote.librivox.dto.LibriVoxBookDto
import org.readaloud.app.data.remote.librivox.dto.LibriVoxFeed
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.Chapter
import org.readaloud.app.domain.model.LanguageTags

/**
 * Maps LibriVox DTOs to domain models. All quirks of the live API are handled here:
 * - placeholder sections (null listen_url, e.g. in-progress projects) are filtered out
 * - playtime is a string of seconds
 * - totaltimesecs may be 0 for books without duration info
 * - cover art fields can be null even when requested
 */

fun LibriVoxFeed.toBooks(): List<Book> = books.map { it.toBook() }

fun LibriVoxBookDto.toBook(): Book {
    val genreNames = genres.mapNotNull { it.name }
    // LibriVox returns language as an English display name; normalise to a tag while
    // retaining the raw value (LanguageTag.native) for provenance and filtering.
    val lang = language?.let { LanguageTags.normalize(it) }
    return Book(
        id = id,
        source = BookSource.LIBRIVOX,
        title = title,
        author = authorDisplayName(),
        genre = genreNames.takeIf { it.isNotEmpty() }?.joinToString(", "),
        description = description,
        coverUrl = coverartThumbnail ?: coverartJpg,
        durationMs = totaltimesecs?.takeIf { it > 0 }?.times(1000),
        language = lang?.tag,
        languageNative = lang?.native,
        narrator = narratorFromSections(),
        genres = genreNames,
        publishedYear = copyrightYear?.trim()?.toIntOrNull(),
    )
}

/**
 * Narrators are per-section in the LibriVox feed; a book is normally read by one
 * or a few readers. Collect unique non-blank display names across all sections.
 */
private fun LibriVoxBookDto.narratorFromSections(): String? =
    sections.flatMap { it.readers }
        .mapNotNull { it.displayName?.takeIf { n -> n.isNotBlank() } }
        .distinct()
        .joinToString(", ")
        .takeIf { it.isNotBlank() }

fun LibriVoxBookDto.toBookDetails(): BookDetails = BookDetails(
    book = toBook(),
    chapters = toChapters(),
)

fun LibriVoxBookDto.authorDisplayName(): String {
    val names = authors.mapNotNull { author ->
        listOfNotNull(author.firstName, author.lastName)
            .joinToString(" ")
            .takeIf { it.isNotBlank() }
    }
    return names.joinToString(", ").ifBlank { "Unknown" }
}

/**
 * Playable chapters only. In-progress projects have sections with null listen_url;
 * they are excluded. Positions are re-indexed 1..N over the playable sections.
 */
fun LibriVoxBookDto.toChapters(): List<Chapter> =
    sections
        .filter { !it.listenUrl.isNullOrBlank() }
        .mapIndexed { index, section ->
            Chapter(
                id = section.id,
                bookId = id,
                bookSource = BookSource.LIBRIVOX,
                position = index + 1,
                title = section.title?.takeIf { it.isNotBlank() } ?: "Chapter ${index + 1}",
                audioUrl = section.listenUrl!!,
                durationMs = section.playtime?.toLongOrNull()?.times(1000),
            )
        }