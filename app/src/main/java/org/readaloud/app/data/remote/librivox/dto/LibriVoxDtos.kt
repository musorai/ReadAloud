// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.librivox.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * DTOs matching the LIVE LibriVox API response shape, verified against recorded
 * fixtures in app/src/test/fixtures/librivox/ on 2026-12-05. Do not "fix" types to
 * match older documentation - the API genuinely returns strings where you expect
 * numbers (id, num_sections, playtime, section_number).
 */
@Serializable
data class LibriVoxFeed(
    val books: List<LibriVoxBookDto> = emptyList(),
    /** Present when the API returns {"error": "..."} (e.g. HTTP 404 for no results). */
    val error: String? = null,
)

@Serializable
data class LibriVoxBookDto(
    val id: String,
    val title: String,
    val description: String? = null,
    /** Book-level language as an English display name ("German", "English"); the
     *  section-level language is unreliable and is not used. */
    val language: String? = null,
    /** Original literary publication year as a string (e.g. "1915"); parsed safely. */
    @SerialName("copyright_year") val copyrightYear: String? = null,
    @SerialName("num_sections") val numSections: String? = null,
    val totaltime: String? = null,
    @SerialName("totaltimesecs") val totaltimesecs: Long? = null,
    @SerialName("url_librivox") val urlLibrivox: String? = null,
    @SerialName("url_iarchive") val urlIarchive: String? = null,
    @SerialName("url_zip_file") val urlZipFile: String? = null,
    val authors: List<LibriVoxAuthorDto> = emptyList(),
    val genres: List<LibriVoxGenreDto> = emptyList(),
    val sections: List<LibriVoxSectionDto> = emptyList(),
    @SerialName("coverart_jpg") val coverartJpg: String? = null,
    @SerialName("coverart_thumbnail") val coverartThumbnail: String? = null,
)

@Serializable
data class LibriVoxReaderDto(
    @SerialName("reader_id") val readerId: String? = null,
    @SerialName("display_name") val displayName: String? = null,
)

@Serializable
data class LibriVoxAuthorDto(
    val id: String? = null,
    @SerialName("first_name") val firstName: String? = null,
    @SerialName("last_name") val lastName: String? = null,
)

@Serializable
data class LibriVoxGenreDto(
    val id: String? = null,
    val name: String? = null,
)

@Serializable
data class LibriVoxSectionDto(
    val id: String,
    @SerialName("section_number") val sectionNumber: String? = null,
    val title: String? = null,
    @SerialName("listen_url") val listenUrl: String? = null,
    val language: String? = null,
    /** Seconds as a string, e.g. "1179". Null or "0" on placeholder sections. */
    val playtime: String? = null,
    @SerialName("file_name") val fileName: String? = null,
    /** Narrators for this section; a clean JSON array of {reader_id, display_name}
     *  (verified live 2026-12-06; the older "stringified list" note was wrong). */
    val readers: List<LibriVoxReaderDto> = emptyList(),
)