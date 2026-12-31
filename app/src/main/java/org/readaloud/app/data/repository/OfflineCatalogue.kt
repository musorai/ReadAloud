// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import androidx.room.withTransaction
import androidx.sqlite.db.SimpleSQLiteQuery
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.json.Json
import org.readaloud.app.data.local.db.ReadAloudDatabase
import org.readaloud.app.data.local.db.entity.OfflineCatalogueEntry
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoveryGenres
import org.readaloud.app.domain.model.DiscoveryQuery
import org.readaloud.app.domain.model.DiscoveryScope
import org.readaloud.app.domain.model.IaAudioType
import org.readaloud.app.domain.model.LanguageTags
import org.readaloud.app.domain.model.SourcePage
import org.readaloud.app.domain.model.isPrivateSource
import org.readaloud.app.domain.model.normalizedAccountKey
import org.readaloud.app.domain.model.persistedJson

/** A bounded, on-device index of catalogue metadata already returned to the app. */
@Singleton
class OfflineCatalogue @Inject constructor(
    private val database: ReadAloudDatabase,
    private val json: Json = persistedJson,
) {
    private val dao = database.offlineCatalogueDao()

    internal fun partition(source: BookSource, settings: AppSettings): String? {
        if (!DiscoveryScope.isEnabled(source, settings)) return null
        val account = source.normalizedAccountKey(
            settings.absUrl,
            settings.absUsername,
            settings.absLibraryId,
        ) ?: return null
        if (!source.isPrivateSource()) return account
        return MessageDigest.getInstance("SHA-256").digest(account.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    suspend fun record(source: BookSource, partition: String, books: List<Book>) {
        val now = System.currentTimeMillis()
        val rows = books.asSequence().filter { it.source == source && it.id.isNotBlank() && it.title.isNotBlank() }
            .distinctBy(Book::id).take(100).map { book ->
                // Keep metadata and stable IDs, never account URLs, credentials or live access evidence.
                val stored = book.copy(
                    url = null, coverUrl = null, rating = null, ratingCount = null,
                    listenersCount = null, reviewCount = null, offlineMetadata = true,
                    description = book.description?.take(4_096),
                )
                OfflineCatalogueEntry(
                    source = source.name,
                    account = partition,
                    recordingId = book.id,
                    searchText = normalize(listOfNotNull(book.title, book.author, book.narrator, book.seriesName).joinToString(" ")),
                    genres = (book.genres + listOfNotNull(book.genre)).map(::normalize).distinct().joinToString("|", "|", "|"),
                    language = LanguageTags.primarySubtag(book.language.orEmpty()),
                    observedAt = now,
                    payload = json.encodeToString(stored),
                )
            }.toList()
        if (rows.isEmpty()) return
        database.withTransaction {
            dao.store(rows)
            dao.trim(source.name, partition, MAX_ROWS_PER_SOURCE)
        }
    }

    suspend fun find(source: BookSource, id: String, settings: AppSettings): Book? =
        partition(source, settings)?.let { key ->
            dao.find(source.name, key, id)?.let { row ->
                runCatching { json.decodeFromString<Book>(row.payload) }.getOrNull()
            }
        }

    suspend fun read(source: BookSource, partition: String, query: DiscoveryQuery, settings: AppSettings, page: Int): SourcePage {
        if (source == BookSource.INTERNET_ARCHIVE && query.iaAudioType != IaAudioType.ALL) return SourcePage(emptyList())
        val genres = offlineGenreTokens(source, query)
        if (query.canonicalGenreIds.isNotEmpty() && genres.isEmpty()) {
            // A canonical genre this source cannot map must never degrade into
            // an unfiltered offline browse.
            return SourcePage(books = emptyList(), fullPage = false, fromCache = true)
        }
        val terms = normalize(query.text).split(' ').filter(String::isNotBlank).distinct().take(12)
        val languages = when {
            query.languagesAll -> emptyList()
            query.languages.isNotEmpty() -> query.languages
            else -> settings.preferredLanguages
        }.mapNotNull(LanguageTags::primarySubtag).distinct()
        val limit = query.pageSize.coerceIn(1, 100)
        val args = mutableListOf<Any>(source.name, partition)
        val sql = buildString {
            append("SELECT * FROM offline_catalogue WHERE source = ? AND account = ?")
            terms.forEach { term ->
                append(" AND instr(searchText, ?) > 0")
                args.add(term)
            }
            if (genres.isNotEmpty()) {
                append(genres.joinToString(" OR ", " AND (", ")") { "instr(genres, ?) > 0" })
                genres.forEach { args.add("|$it|") }
            }
            if (languages.isNotEmpty()) {
                append(languages.joinToString(", ", " AND (language IS NULL OR language IN (", "))") { "?" })
                args.addAll(languages)
            }
            append(" ORDER BY observedAt DESC, recordingId LIMIT ? OFFSET ?")
            args.add(limit + 1)
            args.add(page.coerceIn(0, MAX_ROWS_PER_SOURCE) * limit)
        }
        val rows = dao.read(SimpleSQLiteQuery(sql, args.toTypedArray()))
        return SourcePage(
            books = rows.mapNotNull { row ->
                runCatching { json.decodeFromString<Book>(row.payload) }.getOrNull()
            }.take(limit),
            fromCache = true,
            fullPage = rows.size > limit,
        )
    }

    private companion object {
        const val MAX_ROWS_PER_SOURCE = 4_000
    }
}

private val WORD_SEPARATOR = Regex("[^\\p{L}\\p{N}]+")

private fun normalize(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
        .replace('ё', 'е').replace(WORD_SEPARATOR, " ").trim()

/**
 * Offline genre tokens for [source]. Canonical IDs take precedence over legacy
 * [DiscoveryQuery.genres], matching online execution. Each canonical ID maps
 * to both the source browse action token (slug where applicable) and its
 * catalogue label (Russian labels on akniga/Knigavuhe) because cached
 * [Book.genres] rows store labels on those sources.
 */
internal fun offlineGenreTokens(source: BookSource, query: DiscoveryQuery): List<String> {
    val raw = if (query.canonicalGenreIds.isNotEmpty()) {
        query.canonicalGenreIds.flatMap { id ->
            listOfNotNull(DiscoveryGenres.action(id, source), DiscoveryGenres.catalogueLabel(id, source))
        }
    } else {
        query.genres
    }
    return raw.map(::normalize).filter(String::isNotBlank).distinct()
}
