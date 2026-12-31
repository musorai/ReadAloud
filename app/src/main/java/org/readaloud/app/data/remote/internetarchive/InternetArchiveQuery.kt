// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.internetarchive

import org.readaloud.app.domain.model.LanguageTags

/**
 * Pure Solr query construction for Internet Archive advancedsearch, kept separate
 * from the repository so the language mapping, the escaping and the query shape
 * are unit-testable without a Context or network.
 *
 * The user's preferred languages are normalised tags ("de"); IA indexes ISO 639-2
 * ("ger"/"deu"). Server-side filters must use the source-native value, so tags are
 * converted here (DESIGN.md "Language settings and filtering", plan risk F1).
 */
object InternetArchiveQuery {

    /**
     * Normalised tag -> EVERY ISO 639-2 spelling IA indexes for it (review
     * remediation M7): archive.org items are catalogued inconsistently ("ger"
     * AND "deu" both occur for German), so the clause ORs every variant -
     * picking one spelling silently drops the items indexed under the other.
     */
    val TAG_TO_ISO6392: Map<String, List<String>> = mapOf(
        "en" to listOf("eng"), "de" to listOf("ger", "deu"), "fr" to listOf("fre", "fra"),
        "ru" to listOf("rus"), "es" to listOf("spa"), "it" to listOf("ita"),
        "pt" to listOf("por"), "ja" to listOf("jpn"), "zh" to listOf("chi", "zho"),
        "ar" to listOf("ara"), "nl" to listOf("dut", "nld"), "sv" to listOf("swe"),
        "da" to listOf("dan"), "no" to listOf("nor"), "fi" to listOf("fin"),
        "el" to listOf("gre", "ell"), "tr" to listOf("tur"), "he" to listOf("heb"),
        "ko" to listOf("kor"), "pl" to listOf("pol"),
    )

    /**
     * The user's term as a Lucene field expression (review remediation
     * H31/B20): every whitespace token has its Lucene special characters
     * escaped and is phrase-quoted, tokens joined with AND. The raw term used
     * to be interpolated into `title:(...)`, where a user's `:`, `(` or `NOT`
     * acted as query syntax and broke or re-shaped the search. Quoting makes
     * them literal terms; whether archive.org's parser honours lower-cased
     * operators is unconfirmed, and quoting sidesteps the question entirely.
     */
    internal fun quotedTerm(term: String?): String? {
        val tokens = term?.trim()?.split(Regex("\\s+"))?.filter { it.isNotEmpty() }
            ?: emptyList()
        if (tokens.isEmpty()) return null
        return tokens.joinToString(" AND ") { token ->
            "\"" + LUCENE_SPECIALS.replace(token) { m -> "\\" + m.value } + "\""
        }
    }

    private val LUCENE_SPECIALS = Regex("[+\\-&|!(){}\\[\\]^\"~*?:\\\\/]")

    /**
     * `language:xxx` clause, ORed over every code variant of every preferred
     * language (M7), or null when no preference maps to a code. Tags resolve
     * by PRIMARY subtag (review round 2, item 8): "en-US" maps to the "en"
     * variants instead of filtering nothing.
     */
    fun languageClause(preferredLanguages: List<String>): String? {
        val codes = preferredLanguages
            .mapNotNull { LanguageTags.primarySubtag(it) }
            .flatMap { TAG_TO_ISO6392[it.lowercase()] ?: emptyList() }
            .distinct()
        if (codes.isEmpty()) return null
        return codes.joinToString(" OR ", prefix = "(", postfix = ")") { "language:$it" }
    }

    /** Wildcard collection id: the owner approved ALL archive.org collections. */
    const val ALL_COLLECTIONS = "*"

    /**
     * Builds the query.
     *
     * - A free-text term is matched in the catalogue's own identity fields only
     *   (title, creator, series), each token escaped and phrase-quoted
     *   ([quotedTerm]). IA's default full-text matching is fuzzy to the point
     *   of noise (a "hobbit" search returned three books whose metadata never
     *   contained the word); field-restricted matching was verified live
     *   2026-12-06 to return genuine matches for terms and authors alike.
     * - The collection clause lists the manifest-approved collections; the
     *   wildcard [ALL_COLLECTIONS] removes it entirely (owner decision
     *   2026-12-06: all archive.org collections, rights unverified outside the
     *   documented LibriVox subset).
     * - mediatype:audio keeps the source a catalogue of recordings.
     */
    fun build(collections: List<String>, term: String?, langClause: String?): String {
        val quoted = quotedTerm(term)
        return buildString {
            if (quoted != null) {
                append("(title:(").append(quoted)
                    .append(") OR creator:(").append(quoted)
                    .append(") OR series:(").append(quoted).append(")) AND ")
            }
            if (!collections.contains(ALL_COLLECTIONS)) {
                append(collections.joinToString(" OR ", prefix = "(", postfix = ")") { "collection:$it" })
                append(" AND ")
            }
            append("mediatype:audio")
            if (langClause != null) append(" AND ").append(langClause)
        }
    }

    /** Convenience: term + collections + preferred languages in one call. */
    fun build(collections: List<String>, term: String?, preferredLanguages: List<String>): String =
        build(collections, term, languageClause(preferredLanguages))

    // --- Audio-type clauses (owner decision 2026-12-06) ---
    //
    // IA classifies audio approximately: podcasts carry a subject marker;
    // audiobooks are identifiable via known collections or self-tagging; most
    // items carry no marker. The tagged/rest split below is exact set
    // difference (verified live 2026-12-06: 20 tagged + 381 rest = 401 total
    // for one term), which is what makes "tagged first, then the rest"
    // duplication-free.

    /** Collections treated as audiobook shelves (curated, discoverable). */
    val AUDIOBOOK_COLLECTIONS: List<String> = listOf("librivoxaudio", "folksoundomy_audiobooks")

    /** Positive clause: items identified as audiobooks. */
    fun audiobookTaggedClause(): String =
        "(collection:(${AUDIOBOOK_COLLECTIONS.joinToString(" OR ")}) OR " +
            "subject:(audiobooks OR audiobook))"

    /**
     * Negative clauses: items NOT identified as audiobooks (Solr exclusions).
     * Review A6 + B3: the exclusions are MODE-DEPENDENT - the AUDIOBOOKS
     * mode's rest tail excludes podcasts too (Audiobooks = tagged first,
     * then untagged non-podcast audio); the ALL mode keeps everything
     * untagged, podcasts included.
     */
    fun audiobookRestExclusions(audioType: org.readaloud.app.domain.model.IaAudioType): List<String> {
        val base = AUDIOBOOK_COLLECTIONS.map { "-collection:$it" } +
            listOf("-subject:audiobooks", "-subject:audiobook")
        return if (audioType == org.readaloud.app.domain.model.IaAudioType.AUDIOBOOKS) {
            base + listOf("-subject:podcast")
        } else {
            base
        }
    }

    /** Positive clause: items identified as podcasts. */
    fun podcastClause(): String = "subject:(podcast)"

    /**
     * [extras] are ANDed after the mediatype clause: the podcast clause, the
     * tagged clause, or the rest exclusions (each negation clause appended
     * separately, since Solr negation applies per clause).
     */
    fun buildWithExtras(
        collections: List<String>,
        term: String?,
        langClause: String?,
        extras: List<String>,
    ): String {
        val base = build(collections, term, langClause)
        // Positive clauses AND explicitly; Solr negations ("-" prefixed) ride
        // the implicit AND as space-separated exclusions - the syntax verified
        // live 2026-12-06 ("mediatype:audio -collection:x" -> exact set minus).
        return extras.fold(base) { acc, extra ->
            if (extra.startsWith("-")) "$acc $extra" else "$acc AND $extra"
        }
    }
}
