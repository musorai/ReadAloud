// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.readaloud.app.data.local.db.entity.BookEntity
import org.readaloud.app.data.local.db.entity.ChapterEntity
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.Chapter
import org.readaloud.app.domain.model.NarrationType

// Genres are a List<String> in the domain but a single JSON TEXT column in Room.
private val genreJson = Json

private fun encodeGenres(genres: List<String>): String? =
    if (genres.isEmpty()) null else genreJson.encodeToString(genres)

private fun decodeGenres(value: String?): List<String> =
    value?.let {
        // A malformed stored genre list reads as empty; kotlinx.serialization
        // throws SerializationException, an IllegalArgumentException.
        try {
            genreJson.decodeFromString<List<String>>(it)
        } catch (_: IllegalArgumentException) {
            emptyList()
        }
    }.orEmpty()

fun Book.toEntity(): BookEntity = BookEntity(
    id = id,
    source = source.name,
    title = title,
    author = author,
    genre = genre,
    description = description,
    coverUrl = coverUrl,
    durationMs = durationMs,
    sourceUrl = url,
    language = language,
    languageNative = languageNative,
    narrator = narrator,
    narrationType = narrationType.name,
    genres = encodeGenres(genres),
    seriesName = seriesName,
    seriesId = seriesId,
    seriesPosition = seriesPosition,
    publishedYear = publishedYear,
    releaseDate = releaseDate,
    addedAt = addedAt,
    firstSeenAt = firstSeenAt,
    workKey = workKey,
)

fun BookEntity.toDomainOrNull(): Book? {
    val storedSource = BookSource.fromStoredOrNull(source) ?: return null
    return toDomain(storedSource)
}

/** Legacy non-null path; new persistence reads use [toDomainOrNull]. */
@Suppress("DEPRECATION")
fun BookEntity.toDomain(): Book = toDomain(BookSource.fromStored(source))

private fun BookEntity.toDomain(storedSource: BookSource): Book {
    val genreList = decodeGenres(genres)
    return Book(
        id = id,
        source = storedSource,
        title = title,
        author = author,
        // Keep the single primary genre consistent with the full list when only the
        // list was populated (e.g. a source that sets genres but not genre).
        genre = genre ?: genreList.firstOrNull(),
        description = description,
        coverUrl = coverUrl,
        durationMs = durationMs,
        url = sourceUrl,
        language = language,
        languageNative = languageNative,
        narrator = narrator,
        narrationType = NarrationType.fromStored(narrationType),
        genres = genreList,
        seriesName = seriesName,
        seriesId = seriesId,
        seriesPosition = seriesPosition,
        publishedYear = publishedYear,
        releaseDate = releaseDate,
        addedAt = addedAt,
        firstSeenAt = firstSeenAt,
        workKey = workKey,
    )
}

// The download-state columns (is_downloaded, local_path, downloaded_at) are
// NOT carried into the entity here: the download worker owns them, and the
// cache write must never reset them (F1). The domain -> entity direction
// therefore writes nothing for them; the entity -> domain direction reads
// localPath back so the player can reach the downloaded file (F2.1).

fun Chapter.toEntity(): ChapterEntity = ChapterEntity(
    id = id,
    bookId = bookId,
    bookSource = bookSource.name,
    position = position,
    title = title,
    audioUrl = audioUrl,
    durationMs = durationMs,
    startOffsetMs = startOffsetMs,
    locked = locked,
    fullDurationMs = fullDurationMs,
    localPath = localPath,
)

fun ChapterEntity.toDomainOrNull(): Chapter? {
    val storedSource = BookSource.fromStoredOrNull(bookSource) ?: return null
    return toDomain(storedSource)
}

/** Legacy non-null path; new persistence reads use [toDomainOrNull]. */
@Suppress("DEPRECATION")
fun ChapterEntity.toDomain(): Chapter = toDomain(BookSource.fromStored(bookSource))

private fun ChapterEntity.toDomain(storedSource: BookSource): Chapter = Chapter(
    id = id,
    bookId = bookId,
    bookSource = storedSource,
    position = position,
    title = title,
    audioUrl = audioUrl,
    durationMs = durationMs,
    startOffsetMs = startOffsetMs,
    locked = locked,
    fullDurationMs = fullDurationMs,
    localPath = localPath,
)