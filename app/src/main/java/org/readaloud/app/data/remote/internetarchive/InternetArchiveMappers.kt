package org.readaloud.app.data.remote.internetarchive

import org.readaloud.app.data.remote.internetarchive.dto.IADoc
import org.readaloud.app.data.remote.internetarchive.dto.IAMetadata
import org.readaloud.app.data.remote.internetarchive.dto.IAMetadataResponse
import org.readaloud.app.data.remote.internetarchive.dto.IAFile
import org.readaloud.app.data.remote.internetarchive.dto.creatorName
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
private val AUDIO_FORMATS = setOf(
    "VBR MP3", "64Kbps MP3", "128Kbps MP3", "MP3", "Ogg Vorbis", "Audiobook", "Flac",
)

private fun IAFile.isAudio(): Boolean {
    val fmt = format?.trim()
    if (!fmt.isNullOrBlank()) return AUDIO_FORMATS.any { fmt.equals(it, ignoreCase = true) }
    return AUDIO_EXTENSIONS.any { name.endsWith(it, ignoreCase = true) }
}

/** Pick one quality tier (streaming prefers the smaller 64Kbps MP3), then sort by name. */
private fun selectAudioFiles(files: List<IAFile>): List<IAFile> {
    val audio = files.filter { it.isAudio() }
    for (tier in listOf("64Kbps MP3", "VBR MP3", "Ogg Vorbis", "Audiobook", "128Kbps MP3")) {
        val tierFiles = audio.filter { it.format?.trim().equals(tier, ignoreCase = true) }
        if (tierFiles.isNotEmpty()) return tierFiles.sortedBy { it.name }
    }
    return audio.sortedBy { it.name }
}

fun IADoc.toBook(): Book {
    val lang = language?.let { LanguageTags.normalize(it) }
    return Book(
        id = identifier,
        source = BookSource.INTERNET_ARCHIVE,
        title = title?.takeIf { it.isNotBlank() } ?: identifier,
        author = creator?.takeIf { it.isNotBlank() } ?: "Unknown",
        coverUrl = "https://archive.org/services/img/$identifier",
        language = lang?.tag,
        languageNative = language,
        publishedYear = yearInt(),
    )
}

fun IAMetadataResponse.toBookDetails(): BookDetails {
    val meta = metadata
    val lang = meta.language?.let { LanguageTags.normalize(it) }
    val book = Book(
        id = meta.identifier,
        source = BookSource.INTERNET_ARCHIVE,
        title = meta.title?.takeIf { it.isNotBlank() } ?: meta.identifier,
        author = meta.creatorName() ?: "Unknown",
        coverUrl = "https://archive.org/services/img/${meta.identifier}",
        description = meta.description?.takeIf { it.isNotBlank() },
        language = lang?.tag,
        languageNative = meta.language,
    )
    val chapters = selectAudioFiles(files).mapIndexed { index, file ->
        Chapter(
            id = "${meta.identifier}:${file.name}",
            bookId = meta.identifier,
            bookSource = BookSource.INTERNET_ARCHIVE,
            position = index + 1,
            title = file.title?.takeIf { it.isNotBlank() } ?: file.name.substringBeforeLast('.'),
            audioUrl = "https://archive.org/download/${meta.identifier}/${file.name}",
            durationMs = parseLength(file.length),
        )
    }
    return BookDetails(book = book, chapters = chapters)
}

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