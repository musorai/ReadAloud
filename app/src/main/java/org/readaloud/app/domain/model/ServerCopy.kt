package org.readaloud.app.domain.model

/** Lifecycle of a copy-to-server job and its recorded result. */
enum class CopyStatus { COPYING, COPIED, FAILED }

/**
 * One row per book copied (or being copied) to the user's Audiobookshelf server.
 * Drives the Library badge, the Downloaded-tab queue, and retry.
 */
data class ServerCopy(
    val bookKey: String,
    val itemId: String? = null,
    val status: CopyStatus = CopyStatus.COPYING,
    val copiedAt: Long? = null,
    val bookId: String = "",
    val source: String = "",
    val title: String = "",
    val author: String = "",
)