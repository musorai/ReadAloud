// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.abs

import org.readaloud.app.domain.model.Chapter
import org.readaloud.app.domain.model.PlaybackPosition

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

/**
 * Review MAJOR-2: is this request a RESUME (the caller replays the SAVED
 * local position, so the server's newer value may still win) or an EXPLICIT
 * PICK (the user chose a different chapter/position — the server must never
 * override that)? A request with no chapterId at all is a resume; a request
 * whose chapterId AND position equal the saved local row is a resume too;
 * anything else is a pick.
 */
fun isResumeRequest(chapterId: String?, startPositionMs: Long, local: PlaybackPosition?): Boolean {
    if (chapterId == null) return true
    if (local == null) return false
    return chapterId == local.chapterId && startPositionMs == local.positionMs
}

fun serverResumePositionMs(localUpdatedAtMs: Long?, server: AbsProgress?): Long? {
    if (server == null || server.currentTime <= 0 || server.isFinished) return null
    val serverUpdatedAt = server.lastUpdate
    if (serverUpdatedAt == null || localUpdatedAtMs == null || serverUpdatedAt >= localUpdatedAtMs) {
        return (server.currentTime * 1000).toLong()
    }
    return null
}

/**
 * Maps a book-absolute position onto the chapter list: returns (chapter
 * index, position within that chapter). [chapters] MUST be in position order
 * (the cached ABS listing and [AbsChapterMapper] both are); the input is NOT
 * re-sorted. A position exactly AT a chapter's start offset lands ON that
 * chapter ("boundary at a track start").
 *
 * Review MAJOR-1: chapters past an UNKNOWN duration carry no usable offset
 * (the mapper leaves them at 0), so the mapping never advances into a
 * non-first chapter with a zero offset; with unknown durations the position
 * stays with chapter 0 and can never look finished (M16).
 */
fun mapBookPositionToChapter(chapters: List<Chapter>, bookPositionMs: Long): Pair<Int, Long> {
    if (chapters.isEmpty()) return 0 to bookPositionMs.coerceAtLeast(0)
    if (bookPositionMs <= 0) return 0 to 0L
    var index = 0
    for (i in 1 until chapters.size) {
        val start = chapters[i].startOffsetMs
        // A start offset of 0 on a non-first chapter means UNKNOWN (no
        // accumulated duration) — never advance into it. Only a REAL forward
        // boundary within the position does.
        if (start in 1..bookPositionMs) index = i else break
    }
    var offsetMs = bookPositionMs - chapters[index].startOffsetMs
    val duration = chapters[index].durationMs
    if (duration != null && duration > 0) {
        // Past this chapter's end cannot happen for a known next offset; the
        // clamp only guards the LAST chapter (the book's end).
        offsetMs = offsetMs.coerceIn(0L, duration - 1)
    }
    return index to offsetMs.coerceAtLeast(0)
}

/**
 * Review MAJOR-R1: which queue index a load starts at — the SERVER-resumed
 * chapter when the server won the merge (it overrides the replayed local
 * chapter), else the explicitly requested chapter, else the first.
 */
fun resolveStartIndex(requestedIndex: Int, serverResumeIndex: Int?): Int =
    serverResumeIndex ?: requestedIndex.takeIf { it >= 0 } ?: 0

/**
 * Review MINOR-A: whether a mapped start (chapter [index] at a computed
 * offset) is USABLE. When the target chapter's duration is unknown and it is
 * NOT the book's last chapter, Media3 could run past the offset into chapter
 * k+1 at 0:00 — such a start is rejected (the caller keeps the local
 * position). The last chapter is accepted: running past its offset just
 * reaches the book's real end.
 */
fun isUsableMappedStart(chapters: List<Chapter>, index: Int): Boolean {
    val chapter = chapters.getOrNull(index) ?: return false
    return (chapter.durationMs ?: 0L) > 0 || index == chapters.lastIndex
}
