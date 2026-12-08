package org.readaloud.app.domain.model

/**
 * Lifecycle of a copy-to-server job and its recorded result.
 *
 * The FAILED_* values (F4.8) name the failure reason for the copy queue
 * (F4.9). Adding them needs NO migration: `status` is TEXT and unknown stored
 * values map to FAILED on read, so a rollback degrades safely.
 */
enum class CopyStatus {
    COPYING,
    COPIED,
    /** Generic failure (no more specific reason applies). */
    FAILED,
    /** The server refused the upload folder/file write (HTTP 403). */
    FAILED_FORBIDDEN,
    /** The server has no such library/folder/item (HTTP 404). */
    FAILED_NOT_FOUND,
    /** HTTP 401 after the one silent re-login (F3.6) - renew the session. */
    FAILED_AUTH,
    /**
     * The MANDATORY pre-upload title/author lookup could not decide (the
     * search window was full even after one wider retry): the copy REFUSES to
     * upload instead of risking a duplicate (ABS 2.38 appends duplicates on
     * 200 - F0.6).
     */
    FAILED_INCONCLUSIVE,
}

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