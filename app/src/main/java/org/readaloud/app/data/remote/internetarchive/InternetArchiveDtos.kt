// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.internetarchive.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray

/**
 * Internet Archive API DTOs, verified against the live endpoints on 2026-12-06.
 *
 * advancedsearch.php returns {response:{numFound,start,docs:[...]}}; the metadata
 * API returns {metadata:{...},files:[...]}. IA fields are strings where you might
 * expect numbers (size, length), and identity fields (title, creator, language,
 * description) are string-OR-array depending on how the item was catalogued
 * (review remediation H32/F6.2), so they are parsed leniently as [JsonElement]
 * and flattened with [iaStrings]/[iaJoined].
 */
@Serializable
data class IASearchResponse(val response: IASearchBody = IASearchBody())

@Serializable
data class IASearchBody(
    val numFound: Int = 0,
    val start: Int = 0,
    val docs: List<IADoc> = emptyList(),
)

@Serializable
data class IADoc(
    val identifier: String = "",
    /** String or array of strings (H32). */
    val title: JsonElement? = null,
    /** String or array of strings (H32). */
    val creator: JsonElement? = null,
    /** ISO 639-2 code(s) as indexed by IA, e.g. "eng", ["ger", "deu"]. */
    val language: JsonElement? = null,
    val downloads: Long? = null,
    @SerialName("publicdate") val publicDate: String? = null,
    /** advancedsearch returns year as a JSON number; metadata as needed elsewhere.
     *  Parsed leniently (number or string). */
    val year: JsonElement? = null,
)

/** Year as an int from a number-or-string JSON value; null when absent/unparseable. */
fun IADoc.yearInt(): Int? =
    (year as? JsonPrimitive)?.content?.trim()?.toIntOrNull()

/**
 * The string values of a string-or-array JSON field (H32): a bare string
 * becomes a one-element list, an array keeps its string elements, anything
 * else (null, object, numbers) is empty. Never null itself, so callers chain.
 */
fun JsonElement?.iaStrings(): List<String> = when (this) {
    null -> emptyList()
    is JsonPrimitive -> if (isString) listOf(content) else emptyList()
    is JsonArray -> jsonArray.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
    else -> emptyList()
}

/** The field joined for display ("A, B"); null when it carries no strings. */
fun JsonElement?.iaJoined(): String? =
    iaStrings().filter { it.isNotBlank() }.joinToString(", ").takeIf { it.isNotBlank() }

@Serializable
data class IAMetadataResponse(
    val metadata: IAMetadata = IAMetadata(),
    val files: List<IAFile> = emptyList(),
)

@Serializable
data class IAMetadata(
    val identifier: String = "",
    /** String or array of strings (H32). */
    val title: JsonElement? = null,
    /** IA creator can be a JSON string or an array of strings. */
    val creator: JsonElement? = null,
    /** String or array of 639-2 codes (H32). */
    val language: JsonElement? = null,
    val licenseurl: String? = null,
    /** String or array (IA packs multi-paragraph notes as arrays, H32). */
    val description: JsonElement? = null,
)

/** Display string from a string-or-array JSON value. */
fun IAMetadata.creatorName(): String? = creator.iaJoined()

@Serializable
data class IAFile(
    val name: String = "",
    val source: String? = null,
    /** "VBR MP3", "64Kbps MP3", "Ogg Vorbis", "Audiobook" are audio; the rest are derivatives. */
    val format: String? = null,
    val size: String? = null,
    /** Duration in seconds as a string, e.g. "2465.80". */
    val length: String? = null,
    val title: String? = null,
    /** The file's position inside the item, as IA stores it: a STRING ("1", "2").
     *  The chapter order for M6; null on files (derivatives) that carry none. */
    val track: String? = null,
    val tracks: Int? = null,
)

/** The parsed [IAFile.track]; null when absent or not a number. IA writes
 *  "3/12" (track 3 of 12) - the part BEFORE the slash is the position. */
fun IAFile.trackInt(): Int? =
    track?.trim()?.substringBefore('/')?.toIntOrNull()
