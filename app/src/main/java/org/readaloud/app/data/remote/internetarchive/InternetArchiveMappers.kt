// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.internetarchive

import java.time.LocalDate
import java.time.ZoneOffset
import org.readaloud.app.data.remote.internetarchive.dto.IADoc
import org.readaloud.app.data.remote.internetarchive.dto.IAMetadata
import org.readaloud.app.data.remote.internetarchive.dto.IAMetadataResponse
import org.readaloud.app.data.remote.internetarchive.dto.IAFile
import org.readaloud.app.data.remote.internetarchive.dto.creatorName
import org.readaloud.app.data.remote.internetarchive.dto.iaJoined
import org.readaloud.app.data.remote.internetarchive.dto.iaStrings
import org.readaloud.app.data.remote.internetarchive.dto.trackInt
import org.readaloud.app.data.remote.internetarchive.dto.yearInt
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.Chapter
import org.readaloud.app.domain.model.LanguageTags

/**
 * Maps Internet Archive DTOs to the domain model. Only real audio files become
 * chapters; derivatives (ZIP, BitTorrent, metadata, OCR, cover art) are excluded.
 * A preferred quality tier is selected so a chapter is not duplicated across the
 * VBR/64Kbps/Ogg encodings of the same recording.
 */
private val AUDIO_EXTENSIONS = setOf(".mp3", ".ogg", ".opus", ".m4b", ".m4a", ".flac")

// Allowlist of IA audio tier formats. Derivatives (Essentia, Spectrogram, PNG,
// JPEG, Metadata, ZIP, chOCR, M3U playlists, Scandata, Item Tile, ...) are named
// formats too, so a blocklist would misclassify them; an allowlist is correct.
// "MPEG-4 Audio" is IA's format name for m4a recordings (the field-reported
// Hobbit BBC4 item mapped to ZERO chapters without it: play silently kept the
// previous book, downloads queued nothing).
private val AUDIO_FORMATS = setOf(
    "VBR MP3", "64Kbps MP3", "128Kbps MP3", "MP3", "Ogg Vorbis", "Audiobook", "Flac",
    "MPEG-4 Audio",
)

/**
 * Audio when the format allowlist says so OR the file extension is an audio
 * extension. The extension half matters: IA's format names drift (encodings
 * arrive as "MPEG-4 Audio", "Advanced Audio Format", ...), and a format string
 * outside the allowlist must not hide a file whose extension is unmistakably
 * audio. Derivatives never carry audio extensions (PNG, ZIP, M3U, sqlite,
 * xml, ...), so the union cannot admit a derivative.
 */
private fun IAFile.isAudio(): Boolean {
    val fmt = format?.trim()
    if (!fmt.isNullOrBlank() && AUDIO_FORMATS.any { fmt.equals(it, ignoreCase = true) }) {
        return true
    }
    return AUDIO_EXTENSIONS.any { name.endsWith(it, ignoreCase = true) }
}

/**
 * Chapter order (review remediation M6): by the item's own `track` field when
 * the files carry one, then by NATURAL name order ("track2" after "track10",
 * digit runs compared numerically) - a lexicographic sort would put
 * "chapter_10" before "chapter_2" and shuffle the listening order.
 */
internal fun naturalCompare(a: String, b: String): Int {
    val aRuns = TOKEN_REGEX.findAll(a.lowercase()).toList()
    val bRuns = TOKEN_REGEX.findAll(b.lowercase()).toList()
    for (i in 0 until minOf(aRuns.size, bRuns.size)) {
        val ra = aRuns[i].value
        val rb = bRuns[i].value
        val cmp = when {
            ra[0].isDigit() && rb[0].isDigit() -> {
                val na = ra.toLongOrNull()
                val nb = rb.toLongOrNull()
                if (na != null && nb != null) na.compareTo(nb) else ra.compareTo(rb)
            }
            else -> ra.compareTo(rb)
        }
        if (cmp != 0) return cmp
    }
    return aRuns.size.compareTo(bRuns.size)
}

private val TOKEN_REGEX = Regex("\\d+|\\D+")

private fun sortForPlayback(files: List<IAFile>): List<IAFile> =
    files.sortedWith(
        compareBy<IAFile> { it.trackInt() ?: Int.MAX_VALUE }
            .thenComparator { a, b -> naturalCompare(a.name, b.name) },
    )

/** Pick one quality tier (streaming prefers the smaller 64Kbps MP3), then order for playback. */
private fun selectAudioFiles(files: List<IAFile>): List<IAFile> {
    val audio = files.filter { it.isAudio() }
    for (tier in listOf("64Kbps MP3", "VBR MP3", "Ogg Vorbis", "Audiobook", "128Kbps MP3")) {
        val tierFiles = audio.filter { it.format?.trim().equals(tier, ignoreCase = true) }
        if (tierFiles.isNotEmpty()) return sortForPlayback(tierFiles)
    }
    return sortForPlayback(audio)
}

fun IADoc.toBook(): Book {
    val lang = language.iaStrings().firstNotNullOfOrNull { LanguageTags.normalize(it) }
    val id = identifier
    return Book(
        id = id,
        source = BookSource.INTERNET_ARCHIVE,
        title = title.iaJoined()?.takeIf { it.isNotBlank() } ?: id,
        author = creator.iaJoined()?.takeIf { it.isNotBlank() } ?: "Unknown",
        coverUrl = "https://archive.org/services/img/$id",
        language = lang?.tag,
        languageNative = language.iaStrings().firstOrNull(),
        publishedYear = yearInt(),
        // Review remediation F6.7/B18: IA's publicdate is the catalogue
        // addition date - the addedAt the updates scanner (F8.4) needs, so IA
        // items leave the seen-set path.
        addedAt = publicDate?.let { parseIaDate(it) },
    )
}

/**
 * IA timestamps ("2011-08-11 03:04:05", occasionally ISO with T) to epoch
 * millis at UTC midnight when only a date parses; null when unparseable.
 */
internal fun parseIaDate(raw: String): Long? = try {
    val head = raw.trim().replace('T', ' ').substringBefore(' ')
    LocalDate.parse(head).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
} catch (_: Exception) {
    null
}

/**
 * Details for one metadata response. [requestedId] (M8) fills in the identity
 * when the response's identifier is blank: the book is built with the id the
 * user asked for, never a blank one.
 */
fun IAMetadataResponse.toBookDetails(requestedId: String? = null): BookDetails {
    val meta = metadata
    val id = meta.identifier.takeIf { it.isNotBlank() } ?: requestedId.orEmpty()
    val lang = meta.language.iaStrings().firstNotNullOfOrNull { LanguageTags.normalize(it) }
    val book = Book(
        id = id,
        source = BookSource.INTERNET_ARCHIVE,
        title = meta.title.iaJoined()?.takeIf { it.isNotBlank() } ?: id,
        author = meta.creatorName() ?: "Unknown",
        coverUrl = "https://archive.org/services/img/$id",
        description = meta.description.iaJoined()?.takeIf { it.isNotBlank() },
        language = lang?.tag,
        languageNative = meta.language.iaStrings().firstOrNull(),
    )
    val chapters = selectAudioFiles(files).mapIndexed { index, file ->
        Chapter(
            id = "$id:${file.name}",
            bookId = id,
            bookSource = BookSource.INTERNET_ARCHIVE,
            position = index + 1,
            title = file.title?.takeIf { it.isNotBlank() } ?: file.name.substringBeforeLast('.'),
            // Percent-encoded path segment: IA file names carry spaces ("The
            // Hobbit BBC Radio 4 Drama E1 ... .m4a"); a raw-space URL is not a
            // valid request target for the player.
            audioUrl = "https://archive.org/download/$id/${encodePathSegment(file.name)}",
            durationMs = parseLength(file.length),
        )
    }
    return BookDetails(book = book, chapters = chapters)
}

/** Percent-encode a URL path segment (spaces become %20; IA serves the redirect). */
internal fun encodePathSegment(value: String): String =
    java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")

/**
 * IA's `length` is inconsistent across encodings of the same recording: some files
 * carry decimal seconds ("2465.80"), others MM:SS ("41:05") or HH:MM:SS. Parse both.
 */
internal fun parseLength(length: String?): Long? {
    val trimmed = length?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    if (trimmed.contains(':')) {
        val parts = trimmed.split(':').mapNotNull { it.trim().toDoubleOrNull() }
        if (parts.isEmpty()) return null
        var seconds = 0.0
        for (p in parts) seconds = seconds * 60 + p
        return (seconds * 1000).toLong()
    }
    return trimmed.toDoubleOrNull()?.times(1000)?.toLong()
}

/** Licence/evidence note surfaced on details for the approved collection. */
fun IAMetadata.licenceNote(): String? = licenseurl?.takeIf { it.isNotBlank() }
