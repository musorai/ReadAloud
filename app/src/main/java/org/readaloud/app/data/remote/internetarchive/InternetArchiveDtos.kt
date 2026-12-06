package org.readaloud.app.data.remote.internetarchive.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

/**
 * Internet Archive API DTOs, verified against the live endpoints on 2026-12-06.
 *
 * advancedsearch.php returns {response:{numFound,start,docs:[...]}}; the metadata
 * API returns {metadata:{...},files:[...]}. IA fields are strings where you might
 * expect numbers (size, length), and some (creator) are string-or-array, so they
 * are parsed leniently.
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
    val title: String? = null,
    val creator: String? = null,
    /** ISO 639-2 code as indexed by IA, e.g. "eng", "deu". */
    val language: String? = null,
    val downloads: Long? = null,
    @SerialName("publicdate") val publicDate: String? = null,
    /** advancedsearch returns year as a JSON number; metadata as needed elsewhere.
     *  Parsed leniently (number or string). */
    val year: JsonElement? = null,
)

/** Year as an int from a number-or-string JSON value; null when absent/unparseable. */
fun IADoc.yearInt(): Int? =
    (year as? JsonPrimitive)?.content?.trim()?.toIntOrNull()

@Serializable
data class IAMetadataResponse(
    val metadata: IAMetadata = IAMetadata(),
    val files: List<IAFile> = emptyList(),
)

@Serializable
data class IAMetadata(
    val identifier: String = "",
    val title: String? = null,
    /** IA creator can be a JSON string or an array of strings. */
    val creator: JsonElement? = null,
    val language: String? = null,
    val licenseurl: String? = null,
    val description: String? = null,
)

/** Display string from a string-or-array JSON value. */
fun IAMetadata.creatorName(): String? {
    val el = creator ?: return null
    val texts = when {
        el is JsonPrimitive && el.isString -> listOf(el.content)
        el is kotlinx.serialization.json.JsonArray -> el.jsonArray.mapNotNull {
            (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content
        }
        else -> emptyList()
    }
    return texts.filter { it.isNotBlank() }.joinToString(", ").takeIf { it.isNotBlank() }
}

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
    val tracks: Int? = null,
)