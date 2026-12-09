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
    value?.let { runCatching { genreJson.decodeFromString<List<String>>(it) }.getOrDefault(emptyList()) }
        .orEmpty()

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

fun BookEntity.toDomain(): Book {
    val genreList = decodeGenres(genres)
    return Book(
        id = id,
        source = BookSource.fromStored(source),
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
)

fun ChapterEntity.toDomain(): Chapter = Chapter(
    id = id,
    bookId = bookId,
    bookSource = BookSource.fromStored(bookSource),
    position = position,
    title = title,
    audioUrl = audioUrl,
    durationMs = durationMs,
    startOffsetMs = startOffsetMs,
    locked = locked,
    fullDurationMs = fullDurationMs,
)