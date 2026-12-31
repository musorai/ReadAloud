// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.download

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.readaloud.app.domain.model.Chapter

/**
 * A download UNIT (review remediation plan F4.1, finding C4): the group of
 * chapters that share ONE audio file. akniga delivers a single multi-hour MP3
 * per book with chapters as time offsets, so downloading per CHAPTER would
 * fetch the same file N times and - before this change - count its size N
 * times in every storage total.
 *
 * The unit KEY is a stable id, never the URL (Knigavuhe rotates its CDN URLs
 * and ABS URLs follow the base URL, so a URL-derived name would orphan the
 * file on every rotation): the lowest chapter id of a shared-file group, or
 * the chapter id when the chapter shares nothing. The same chapter set always
 * yields the same key, whatever order the caller passes the chapters in.
 *
 * The file name is the key plus the real extension (URL path first, else the
 * response Content-Type; `mp3` when neither says). Legacy `<chapterId>.mp3`
 * files from before the units change stay readable: the database rows carry
 * their `local_path` and nothing here rewrites or deletes them.
 */
data class DownloadUnit(
    /** Stable unit key (the lowest chapter id of the group, else the chapter id). */
    val key: String,
    /** The shared audio URL (the first chapter's; the group was built on it). */
    val audioUrl: String,
    /** All chapters of the unit, in book order. */
    val chapters: List<Chapter>,
) {
    /** The legacy per-chapter file name this unit may still be downloaded under (F1.5 recovery). */
    internal val legacyStems: List<String> get() = chapters.map { it.id }
}

/**
 * Groups [chapters] into [DownloadUnit]s. Chapters sharing an audio URL share
 * one unit; the list is ordered by the units' first chapter position, and each
 * unit's chapters are in book order.
 */
fun downloadUnits(chapters: List<Chapter>): List<DownloadUnit> =
    chapters
        .groupBy { it.audioUrl }
        .values
        .map { group ->
            val ordered = group.sortedWith(compareBy({ it.position }, { it.id }))
            DownloadUnit(
                key = ordered.minOf { it.id },
                audioUrl = ordered.first().audioUrl,
                chapters = ordered,
            )
        }
        .sortedWith(compareBy({ it.chapters.first().position }, { it.key }))

/** The unit containing [chapterId], or null when the chapter is not part of these units. */
fun List<DownloadUnit>.containing(chapterId: String): DownloadUnit? =
    firstOrNull { unit -> unit.chapters.any { it.id == chapterId } }

/**
 * The real extension of [audioUrl]'s path ("mp3", "m4a", ...), or null when the
 * URL carries none (or a query-string-looking one). Checked against the actual
 * file name characters so a weird id cannot smuggle a path separator.
 */
fun urlExtension(audioUrl: String): String? {
    val last = audioUrl.toHttpUrlOrNull()?.pathSegments?.lastOrNull() ?: return null
    val dot = last.lastIndexOf('.')
    if (dot <= 0 || dot == last.length - 1) return null
    val ext = last.substring(dot + 1)
    return ext.takeIf { it.length <= 5 && it.all { c -> c.isLetterOrDigit() } }?.lowercase()
}

/**
 * The file extension for a Content-Type ("audio/mpeg" -> "mp3"), null when the
 * type is unknown. The set is what real audiobook servers answer with; the
 * worker falls back to `mp3` when neither the URL nor this map says anything.
 */
fun contentTypeExtension(contentType: String?): String? {
    val type = contentType?.substringBefore(';')?.trim()?.lowercase() ?: return null
    return when (type) {
        "audio/mpeg", "audio/mp3", "audio/x-mpeg", "application/octet-stream" -> "mp3"
        "audio/mp4", "audio/m4a", "audio/x-m4a", "video/mp4" -> "m4a"
        "audio/webm" -> "webm"
        "audio/aac", "audio/x-hx-aac-adts", "audio/aacp" -> "aac"
        "audio/ogg", "application/ogg", "audio/vorbis", "audio/opus" -> "ogg"
        "audio/flac", "audio/x-flac" -> "flac"
        "audio/wav", "audio/x-wav", "audio/wave" -> "wav"
        else -> null
    }
}

/**
 * The final file of a unit inside [dir]: `<key>.<extension>`. [contentType]
 * breaks ties when the URL has no extension. The caller renames the finished
 * `.part` file onto this name (F4.2), replacing any legacy file in the way.
 * The key is sanitized as a FILE NAME part (F3's M3: an ABS ino id must never
 * smuggle path separators; normal ids stay byte-identical).
 */
fun unitFile(dir: java.io.File, key: String, audioUrl: String, contentType: String?): java.io.File =
    java.io.File(dir, "${org.readaloud.app.data.remote.abs.AbsUrls.sanitizeFileNamePart(key)}.${urlExtension(audioUrl) ?: contentTypeExtension(contentType) ?: "mp3"}")
