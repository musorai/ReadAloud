// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.imports

import java.security.MessageDigest
import java.util.Locale
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoveryScope
import org.readaloud.app.domain.model.SeriesCrossMatcher
import org.readaloud.app.domain.model.WorkState

data class LibraryHoldingKey(val source: LibraryFileFormat, val library: String, val identity: String) {
    // Navigation state carries an opaque identifier rather than imported names or titles.
    val routeId: String by lazy { libraryDigest(source.name, library, identity) }
}

enum class LibraryReadingStatus { UNKNOWN, UNREAD, READING, FINISHED }
enum class LibraryFormatGroup { UNKNOWN, EBOOK, AUDIOBOOK, PRINT }

data class LibraryHolding(
    val key: LibraryHoldingKey,
    val book: ImportedBook,
    val completionOverride: LibraryReadingStatus?,
    val ratingOverride: Int?,
    val hasRatingOverride: Boolean,
    val linkedRecording: LibraryAudioOption? = null,
) {
    val rating: Float? get() = if (hasRatingOverride) ratingOverride?.toFloat() else book.rating

    val status: LibraryReadingStatus get() = completionOverride ?: when {
        book.finishedOn.isNotEmpty() -> LibraryReadingStatus.FINISHED
        else -> when (book.status.trim().lowercase(Locale.ROOT)) {
            "read", "finished", "completed" -> LibraryReadingStatus.FINISHED
            "reading", "currently-reading", "in-progress", "listening" -> LibraryReadingStatus.READING
            "unread", "to-read", "not-started", "want-to-read" -> LibraryReadingStatus.UNREAD
            else -> LibraryReadingStatus.UNKNOWN
        }
    }

    val format: LibraryFormatGroup get() = when (book.format.trim().lowercase(Locale.ROOT)) {
        "ebook", "e-book", "kindle edition", "epub", "digital book" -> LibraryFormatGroup.EBOOK
        "audiobook", "audio", "audible audio", "audio cd", "audio download" -> LibraryFormatGroup.AUDIOBOOK
        "print", "paperback", "hardcover", "hardback", "mass market paperback" -> LibraryFormatGroup.PRINT
        else -> LibraryFormatGroup.UNKNOWN
    }

    fun matches(search: String): Boolean = search.trim().split(Regex("\\s+")).all { part ->
        listOf(book.title, book.author, book.narrator, book.series).any { it.contains(part, ignoreCase = true) }
    }
}

/** Import status applies to a catalogue work only after the listener confirms its identity. */
internal fun List<LibraryHolding>.completedRecordingLinks(
    settings: AppSettings,
    workStates: List<WorkState>,
): List<LibraryAudioOption> {
    val markedUnread = workStates.filterNot(WorkState::readElsewhere).map(WorkState::workKey).toSet()
    return asSequence()
        .filter { it.status == LibraryReadingStatus.FINISHED }
        .mapNotNull(LibraryHolding::linkedRecording)
        .filter { link ->
            link.matchesAccount(settings) &&
                link.workKey !in markedUnread && "rec:${link.source.name}:${link.id}" !in markedUnread
        }
        .toList()
}

internal fun List<LibraryHolding>.confirmedWorkKeys(settings: AppSettings): Map<Pair<BookSource, String>, String> {
    val enabled = DiscoveryScope.enabledSources(settings)
    return mapNotNull(LibraryHolding::linkedRecording)
        .filter { it.source in enabled && it.matchesAccount(settings) && !it.workKey.isNullOrBlank() }
        .groupBy { it.source to it.id }
        .mapNotNull { (recording, links) ->
            links.mapNotNull { it.workKey }.distinct().singleOrNull()?.let { recording to it }
        }.toMap()
}

/** Personal series choices backed by a confirmed link to a work on the current page. */
internal fun List<LibraryHolding>.relatedPersonalSeries(
    seriesName: String,
    books: List<Book>,
    settings: AppSettings,
): List<LibraryAudioOption> {
    if (!DiscoveryScope.isEnabled(BookSource.ABS_SERVER, settings)) return emptyList()
    val name = SeriesCrossMatcher.normalizeName(seriesName)
    if (name.isBlank()) return emptyList()
    val workKeys = books.mapNotNull { it.workKey?.takeIf(String::isNotBlank) }.toSet()
    return mapNotNull(LibraryHolding::linkedRecording).filter { link ->
        link.source == BookSource.ABS_SERVER && link.workKey in workKeys && link.matchesAccount(settings) &&
            !link.seriesId.isNullOrBlank() && SeriesCrossMatcher.normalizeName(link.seriesName) == name
    }.distinctBy(LibraryAudioOption::seriesId)
}

/** Identify imported rows from the user's collection through an explicit recording link.
 *  Their reported positions stay separate from the provider's reading order.
 */
internal fun List<LibraryHolding>.seriesExtras(
    source: BookSource,
    seriesId: String,
    recordings: List<Book>,
    settings: AppSettings,
): List<LibraryHolding> {
    data class CollectionSeries(val format: LibraryFileFormat, val library: String, val series: String, val author: Set<String>)
    fun LibraryHolding.collectionSeries() = CollectionSeries(
        key.source, key.library, SeriesCrossMatcher.normalizeName(book.series), SeriesCrossMatcher.authorTokens(book.author),
    ).takeIf { it.series.isNotEmpty() && it.author.isNotEmpty() }

    val enabled = DiscoveryScope.enabledSources(settings)
    fun LibraryHolding.usableLink() = linkedRecording?.takeIf { it.matchesAccount(settings) && it.source in enabled }
    val byRecording = recordings.associateBy { it.source to it.id }
    val workKeys = recordings.mapNotNull(Book::workKey).filter(String::isNotBlank).toSet()
    val anchors = mapNotNull { holding ->
        val link = holding.usableLink() ?: return@mapNotNull null
        if (link.source == source && link.seriesId == seriesId && byRecording[link.source to link.id] != null) {
            holding.collectionSeries()
        } else null
    }.toSet()
    if (anchors.isEmpty()) return emptyList()
    return filter { holding ->
        val link = holding.usableLink()
        holding.collectionSeries() in anchors &&
            (holding.linkedRecording == null || link != null) &&
            (link == null || byRecording[link.source to link.id] == null &&
                link.workKey !in workKeys &&
                (link.source != source || link.seriesId == seriesId))
    }.sortedBy { SeriesCrossMatcher.parsePosition(it.book.seriesPosition) ?: Double.MAX_VALUE }
}

internal fun libraryDigest(vararg fields: String): String {
    val payload = fields.joinToString("") { "${it.length}:$it" }
    val bytes = MessageDigest.getInstance("SHA-256").digest(payload.toByteArray())
    return bytes.joinToString("") { byte -> "%02x".format(byte) }
}
