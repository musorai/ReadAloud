// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

import java.util.Locale

/**
 * How a recording is narrated. Product doc section 4 requires distinguishing human,
 * synthetic, and unknown narration; synthetic collections are labelled and never
 * silently mixed into human shelves. UNKNOWN is explicit and is not guessed.
 */
enum class NarrationType {
    HUMAN,
    SYNTHETIC,
    UNKNOWN,
    ;

    companion object {
        fun fromStored(value: String?): NarrationType =
            entries.firstOrNull { it.name == value } ?: UNKNOWN
    }
}

/**
 * Language identity for a recording.
 *
 * [tag] is the normalised BCP-47 primary subtag ("en", "de"); [native] is the
 * source's own representation ("German" for LibriVox, "deu" for Internet Archive's
 * ISO 639-2 index, the Audiobookshelf filterdata value). Server-side filters must
 * use [native]; client-side filtering and user preference matching use [tag].
 * A null [tag] means unknown - never guessed from script.
 */
data class LanguageTag(
    val tag: String,
    val native: String? = null,
)

object LanguageTags {

    /**
     * Three-letter (and a few two-letter oddities) to two-letter primary subtags.
     * Product doc section 4 lists the canonical aliases; the table also covers the
     * common ones needed by the new sources.
     */
    private val CODE_ALIASES = mapOf(
        "eng" to "en", "ger" to "de", "deu" to "de", "fra" to "fr", "fre" to "fr",
        "rus" to "ru", "pol" to "pl", "spa" to "es", "est" to "et", "ita" to "it",
        "por" to "pt", "jpn" to "ja", "chi" to "zh", "zho" to "zh", "ara" to "ar",
        "hin" to "hi", "ben" to "bn", "tam" to "ta", "tel" to "te", "urd" to "ur",
        "ukr" to "uk", "ces" to "cs", "cze" to "cs", "nld" to "nl", "dut" to "nl",
        "swe" to "sv", "nor" to "no", "dan" to "da", "fin" to "fi", "ell" to "el",
        "gre" to "el", "tur" to "tr", "heb" to "he", "kor" to "ko", "kat" to "ka",
        "hye" to "hy", "arm" to "hy", "bul" to "bg", "ron" to "ro", "rum" to "ro",
        "hun" to "hu", "lav" to "lv", "lit" to "lt",
    )
    // Review remediation M5: "est" is Estonian (ISO 639-2), mapped to "et" -
    // it wrongly mapped to Spanish ("es") before. The junk "*2" keys ("ell2",
    // "est2") are deleted: no source emits them.

    /**
     * LibriVox returns language as an English display name ("German", "French");
     * map the ones the new sources and smoke tests need. Anything unmapped falls
     * through to [CODE_ALIASES] or a subtag-preserving pass-through, then unknown.
     */
    private val DISPLAY_NAMES = mapOf(
        "english" to "en", "german" to "de", "french" to "fr", "russian" to "ru",
        "polish" to "pl", "spanish" to "es", "italian" to "it", "portuguese" to "pt",
        "japanese" to "ja", "chinese" to "zh", "arabic" to "ar", "hindi" to "hi",
        "ukrainian" to "uk", "dutch" to "nl", "swedish" to "sv", "norwegian" to "no",
        "danish" to "da", "finnish" to "fi", "greek" to "el", "turkish" to "tr",
        "hebrew" to "he", "korean" to "ko", "czech" to "cs", "bulgarian" to "bg",
        "romanian" to "ro", "hungarian" to "hu", "latvian" to "lv", "lithuanian" to "lt",
        "multilingual" to null, // explicitly not a single language
    )

    /**
     * Normalise a raw source language value to a [LanguageTag], preserving any
     * regional/script subtags (e.g. "zh-Hant", "en-US"). Returns null for values
     * that cannot be resolved to a known language; never guesses from script.
     */
    fun normalize(raw: String?): LanguageTag? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        // Preserve a primary-subtag plus optional region/script (e.g. "en-US").
        val parts = trimmed.split("-", "_")
        val primaryRaw = parts[0]
        val suffix = if (parts.size > 1) "-" + parts.drop(1).joinToString("-") else ""
        val lower = primaryRaw.lowercase(Locale.ROOT)
        // A mapped alias wins; a DISPLAY_NAMES entry mapped to null (e.g. "Multilingual")
        // yields null here and is treated as unknown; a bare two-letter code passes
        // through; any longer unmapped code is unknown (never guessed from script).
        val mapped = CODE_ALIASES[lower] ?: DISPLAY_NAMES[lower]
        val primary = when {
            mapped != null -> mapped
            primaryRaw.length == 2 -> lower
            else -> null
        } ?: return null
        return LanguageTag(tag = primary + suffix, native = trimmed)
    }

    /**
     * The primary subtag of a language tag ("en-US" -> "en"); a tag with no
     * suffix is its own primary. Comparison by primary subtag (review
     * remediation F6.3): a recording tagged "en-US" satisfies an "en"
     * preference, and vice versa.
     */
    fun primarySubtag(tag: String?): String? =
        tag?.trim()?.split("-", "_")?.firstOrNull { it.isNotBlank() }?.lowercase(Locale.ROOT)

    /** True when [tag]'s primary subtag equals [preference]'s primary subtag. */
    fun matchesPrimary(tag: String?, preference: String): Boolean {
        val a = primarySubtag(tag) ?: return false
        return a == primarySubtag(preference)
    }

    /** Human-readable language name for a normalised tag, via the platform locale. */
    fun displayName(tag: String?): String? {
        if (tag.isNullOrBlank()) return null
        return org.readaloud.app.util.catching {
            Locale.forLanguageTag(tag).getDisplayName(Locale.getDefault())
        }
            .getOrNull()
            ?.takeIf { it.isNotBlank() && it != tag }
    }
}