package org.readaloud.app.data.imports

import java.security.MessageDigest
import java.util.Locale
import org.readaloud.app.domain.model.AppSettings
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
    val rating: Int? get() = if (hasRatingOverride) ratingOverride else book.rating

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

internal fun libraryDigest(vararg fields: String): String {
    val payload = fields.joinToString("") { "${it.length}:$it" }
    val bytes = MessageDigest.getInstance("SHA-256").digest(payload.toByteArray())
    return bytes.joinToString("") { byte -> "%02x".format(byte) }
}
