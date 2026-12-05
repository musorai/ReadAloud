package org.readaloud.app.data.local

import org.readaloud.app.data.local.db.entity.BookEntity
import org.readaloud.app.data.local.db.entity.ChapterEntity
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.Chapter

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
)

fun BookEntity.toDomain(): Book = Book(
    id = id,
    source = BookSource.fromStored(source),
    title = title,
    author = author,
    genre = genre,
    description = description,
    coverUrl = coverUrl,
    durationMs = durationMs,
    url = sourceUrl,
)

fun Chapter.toEntity(): ChapterEntity = ChapterEntity(
    id = id,
    bookId = bookId,
    bookSource = bookSource.name,
    position = position,
    title = title,
    audioUrl = audioUrl,
    durationMs = durationMs,
    startOffsetMs = startOffsetMs,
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
)