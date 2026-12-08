package org.readaloud.app.data.remote.abs

import org.readaloud.app.domain.model.Chapter

/**
 * F3.7: the server-side progress merge and the coordinate mapping, pure so
 * unit tests exercise them ([AbsProgressMergeTest]).
 *
 * Merge rule (DESIGN.md): per book, the progress with the NEWER timestamp
 * wins — the server's `lastUpdate` (epoch ms, recorded live in
 * progress_get.json) against the local row's `updatedAt`. Ties and missing
 * timestamps prefer the server. A finished server book, a zero server time
 * and a missing server record never win: the local/caller value stays.
 *
 * The server position is BOOK-ABSOLUTE (seconds in the API, ms here); the
 * player queue addresses chapters, so a winning server position maps back to
 * (chapter index, offset within that chapter) with [mapBookPositionToChapter].
 */
fun serverResumePositionMs(localUpdatedAtMs: Long?, server: AbsProgress?): Long? {
    if (server == null || server.currentTime <= 0 || server.isFinished) return null
    val serverUpdatedAt = server.lastUpdate
    if (serverUpdatedAt == null || localUpdatedAtMs == null || serverUpdatedAt >= localUpdatedAtMs) {
        return (server.currentTime * 1000).toLong()
    }
    return null
}

/**
 * Maps a book-absolute position onto the (position-ordered) chapter list:
 * returns (chapter index, position within that chapter). A position exactly
 * AT a chapter's start offset lands ON that chapter ("boundary at a track
 * start"). When the chapters carry no usable durations/offsets (all zero —
 * "unknown durations"), the position cannot be placed beyond the first
 * chapter and the raw offset stays with chapter 0, never pretending to be
 * finished (M16).
 */
fun mapBookPositionToChapter(chapters: List<Chapter>, bookPositionMs: Long): Pair<Int, Long> {
    if (chapters.isEmpty()) return 0 to bookPositionMs.coerceAtLeast(0)
    if (bookPositionMs <= 0) return 0 to 0L
    val ordered = chapters.sortedBy { it.position }
    var index = 0
    for (i in 1 until ordered.size) {
        val start = ordered[i].startOffsetMs
        // A start offset of 0 (unknown durations — M16) never advances the
        // chapter; only a REAL forward boundary within the position does.
        if (start in 1..bookPositionMs) index = i else break
    }
    var offsetMs = bookPositionMs - ordered[index].startOffsetMs
    val duration = ordered[index].durationMs
    if (duration != null && duration > 0) {
        // Past this chapter's end cannot happen for a known next offset; the
        // clamp only guards the LAST chapter (the book's end).
        offsetMs = offsetMs.coerceIn(0L, duration - 1)
    }
    return index to offsetMs.coerceAtLeast(0)
}
