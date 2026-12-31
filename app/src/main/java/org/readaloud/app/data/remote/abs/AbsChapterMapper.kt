// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.abs

import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.Chapter

/**
 * C6: maps an ABS library item into player chapters.
 *
 * Live fixtures (`app/src/test/fixtures/abs/live/item_*.json`) decide the
 * shape: WITHOUT `?expanded=1` the server sends NO `media.tracks`, only
 * `media.audioFiles` (plus `media.chapters`); WITH it, `media.tracks` carries
 * the 1-based `index`, `ino`, `title`, `duration`, `startOffset` and a
 * hostless `contentUrl`. So: chapters come from tracks when present, else one
 * chapter per audio file (ordered by `index`) — A5: files marked `exclude` or
 * `invalid` are skipped, they stay on the server's list but are not playable
 * chapters — else the defensive single chapter at file/0. Ids stay stable
 * `<itemId>-<ino>` in every path, so a cached chapter keeps its identity
 * across expanded and non-expanded reads; `ino` travels as the server's
 * STRING end to end (A4).
 */
object AbsChapterMapper {

    fun chapters(item: AbsItem, fileUrl: (ino: String) -> String): List<Chapter> {
        // NIT: a track without an ino cannot produce a usable id or a file URL
        // ("file/" and "<id>-") — treat it as unusable; if NOTHING usable
        // remains, the audioFiles fallback (and then the defensive chapter)
        // still applies.
        val tracks = item.media?.tracks.orEmpty().filter { it.ino.isNotBlank() }
        if (tracks.isNotEmpty()) {
            // F3.7: chapters carry the durations and book-absolute start
            // offsets the player's progress coordinates need (seconds -> ms).
            return tracks.sortedBy { it.index }.mapIndexed { index, track ->
                Chapter(
                    id = "${item.id}-${track.ino}",
                    bookId = item.id,
                    bookSource = BookSource.ABS_SERVER,
                    position = index + 1,
                    title = track.displayTitle(index),
                    audioUrl = fileUrl(track.ino),
                    durationMs = track.duration?.let { (it * 1000).toLong() },
                    startOffsetMs = track.startOffset?.let { (it * 1000).toLong() } ?: 0L,
                )
            }
        }
        val audioFiles = item.media?.audioFiles
            .orEmpty()
            .filter { it.ino.isNotBlank() && it.exclude != true && it.invalid != true }
        if (audioFiles.isNotEmpty()) {
            // One chapter per file, ordered by index; start offsets accumulate
            // the preceding KNOWN durations (F3.7). Once ONE duration is
            // unknown, every LATER offset is unknown too (review MAJOR-1): it
            // stays 0, and consumers (the reporter, the reverse mapping)
            // derive "coordinates unknown" from the duration list.
            var offsetMs = 0L
            var offsetsKnown = true
            return audioFiles.sortedBy { it.index }.mapIndexed { index, file ->
                val durationMs = file.duration?.let { (it * 1000).toLong() }?.takeIf { it > 0 }
                val chapter = Chapter(
                    id = "${item.id}-${file.ino}",
                    bookId = item.id,
                    bookSource = BookSource.ABS_SERVER,
                    position = index + 1,
                    title = file.metadata?.filename?.substringBeforeLast('.')
                        ?: "Chapter ${index + 1}",
                    audioUrl = fileUrl(file.ino),
                    durationMs = durationMs,
                    startOffsetMs = if (offsetsKnown) offsetMs else 0L,
                )
                if (durationMs != null) offsetMs += durationMs else offsetsKnown = false
                chapter
            }
        }
        return listOf(
            Chapter(
                id = "${item.id}-0",
                bookId = item.id,
                bookSource = BookSource.ABS_SERVER,
                position = 1,
                title = item.media?.metadata?.title ?: item.id,
                audioUrl = fileUrl("0"),
            ),
        )
    }

    /** Track title without a filename extension ("Track 1.mp3" -> "Track 1"). */
    private fun AbsTrack.displayTitle(index: Int): String =
        metadata?.title
            ?: metadata?.filename?.substringBeforeLast('.')
            ?: title?.substringBeforeLast('.')
            ?: audioFile?.metadata?.filename?.substringBeforeLast('.')
            ?: "Chapter ${index + 1}"
}
