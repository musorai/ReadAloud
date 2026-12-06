package org.readaloud.app.data.remote.internetarchive

/**
 * Pure Solr query construction for Internet Archive advancedsearch, kept separate
 * from the repository so the language mapping and query shape are unit-testable
 * without a Context or network.
 *
 * The user's preferred languages are normalised tags ("de"); IA indexes ISO 639-2
 * ("ger"/"deu"). Server-side filters must use the source-native value, so tags are
 * converted here (DESIGN.md "Language settings and filtering", plan risk F1).
 */
object InternetArchiveQuery {

    // Normalised tag -> IA ISO 639-2. IA accepts both "ger" and "deu"; "ger" is the
    // more common Solr code for German on archive.org.
    val TAG_TO_ISO6392: Map<String, String> = mapOf(
        "en" to "eng", "de" to "ger", "fr" to "fre", "ru" to "rus", "es" to "spa",
        "it" to "ita", "pt" to "por", "ja" to "jpn", "zh" to "chi", "ar" to "ara",
        "nl" to "dut", "sv" to "swe", "da" to "dan", "no" to "nor", "fi" to "fin",
        "el" to "gre", "tr" to "tur", "he" to "heb", "ko" to "kor", "pl" to "pol",
    )

    /** `language:xxx` clause (ORed for several), or null when no language is set. */
    fun languageClause(preferredLanguages: List<String>): String? {
        if (preferredLanguages.isEmpty()) return null
        val codes = preferredLanguages.mapNotNull { TAG_TO_ISO6392[it.lowercase()] }
        if (codes.isEmpty()) return null
        return if (codes.size == 1) "language:${codes.first()}"
        else codes.joinToString(" OR ", prefix = "(", postfix = ")") { "language:$it" }
    }

    /** Wildcard collection id: the owner approved ALL archive.org collections. */
    const val ALL_COLLECTIONS = "*"

    /**
     * Builds the query.
     *
     * - A free-text term is matched in the catalogue's own identity fields only
     *   (title, creator, series). IA's default full-text matching is fuzzy to the
     *   point of noise (a "hobbit" search returned three books whose metadata
     *   never contained the word); field-restricted matching was verified live
     *   2026-12-06 to return genuine matches for terms and authors alike.
     * - The collection clause lists the manifest-approved collections; the
     *   wildcard [ALL_COLLECTIONS] removes it entirely (owner decision
     *   2026-12-06: all archive.org collections, rights unverified outside the
     *   documented LibriVox subset).
     * - mediatype:audio keeps the source a catalogue of recordings.
     */
    fun build(collections: List<String>, term: String?, langClause: String?): String = buildString {
        if (!term.isNullOrBlank()) {
            val t = term.trim()
            append("(title:(").append(t).append(") OR creator:(").append(t).append(") OR series:(").append(t).append(")) AND ")
        }
        if (!collections.contains(ALL_COLLECTIONS)) {
            append(collections.joinToString(" OR ", prefix = "(", postfix = ")") { "collection:$it" })
            append(" AND ")
        }
        append("mediatype:audio")
        if (langClause != null) append(" AND ").append(langClause)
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

    /** Negative clauses: items NOT identified as audiobooks (Solr exclusions). */
    fun audiobookRestExclusions(): List<String> =
        AUDIOBOOK_COLLECTIONS.map { "-collection:$it" } +
            listOf("-subject:audiobooks", "-subject:audiobook")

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