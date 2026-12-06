package org.readaloud.app.domain.model

import kotlinx.serialization.Serializable

/**
 * A single audiobook, unified across sources. IDs are only unique within a source,
 * so every query and cache key must carry [source] alongside [id].
 *
 * [Serializable] because search results are cached to Room as JSON (Task 2.3).
 */
@Serializable
enum class BookSource {
    LIBRIVOX,
    AKNINGA,
    // Named ABS_SERVER (not AUDIOBOOKSHELF): the Kotlin toolchain mis-resolves the
    // literal member name on this @Serializable enum; the short name compiles.
    // User-facing name stays "Audiobookshelf".
    ABS_SERVER,
    ;

    companion object {
        // Lenient: a value written by a newer version must never crash an older
        // one's Room Flow paths (sideloaded app can be downgraded).
        fun fromStored(value: String): BookSource = entries.firstOrNull { it.name == value } ?: LIBRIVOX
    }
}

@Serializable
data class Book(
    val id: String,
    val source: BookSource,
    val title: String,
    val author: String,
    val genre: String? = null,
    val description: String? = null,
    val coverUrl: String? = null,
    val durationMs: Long? = null,
    /** Source page URL (akniga slug page); used to re-fetch metadata and as Referer. */
    val url: String? = null,
)

/**
 * [startOffsetMs] is non-zero for sources that pack multiple chapters into one audio
 * file (akniga delivers one MP3 per book with time-offset chapters). Players must seek
 * or clip to this offset when starting the chapter.
 */
data class Chapter(
    val id: String,
    val bookId: String,
    val bookSource: BookSource,
    val position: Int,
    val title: String,
    val audioUrl: String,
    val durationMs: Long? = null,
    val startOffsetMs: Long = 0,
)

data class BookDetails(
    val book: Book,
    val chapters: List<Chapter>,
)

/**
 * [genre] when set triggers a genre browse query (verified-working genre names only -
 * see plan Phase 2). When null, [query] is a text search (title/author prefix merge).
 */
data class SearchQuery(
    val query: String,
    val source: BookSource,
    val genre: String? = null,
    val page: Int = 0,
    val pageSize: Int = 20,
)