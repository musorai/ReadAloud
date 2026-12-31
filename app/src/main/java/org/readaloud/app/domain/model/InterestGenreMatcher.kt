// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

/**
 * Matches a published genre label set against selected canonical interest
 * genres ([DiscoveryGenres.ALL] IDs). Only explicit labels or the source's own
 * verified browse labels count - never a provider's mere ability to browse a
 * genre and never generic parent buckets like "Fiction" or "Audiobooks".
 */
object InterestGenreMatcher {

    /** Live-verified US Audible root/leaf category IDs for bounded category charts. */
    private val AUDIBLE_CATEGORY_IDS: Map<String, String> = mapOf(
        "fantasy_scifi" to "18580606011",
        "detective_thriller" to "18574597011",
        "fiction_prose" to "18574426011",
        "horror_mystery" to "18574490011",
        "classics" to "18574449011",
        "history" to "18573518011",
        "adventure" to "18574427011",
        "science_nonfiction" to "18580540011",
        "biography" to "18571951011",
        "psychology_philosophy" to "18574651011",
        // Poetry has no verified Audible category in the canonical genre map.
        "children" to "18572091011",
        "romance" to "18580518011",
        "drama_comedy" to "18574450011",
        "humor" to "24427740011",
        "religion" to "18574839011",
        "business" to "18572029011",
    )

    fun audibleCategoryId(genreId: String): String? = AUDIBLE_CATEGORY_IDS[genreId]

    private val SYNONYMS: Map<String, Set<String>> = mapOf(
        "fantasy_scifi" to setOf(
            "science fiction & fantasy", "sci-fi & fantasy", "science fiction and fantasy",
            "science fiction", "sci-fi", "fantasy", "fantasy & magic",
        ),
        "detective_thriller" to setOf(
            "mystery, thriller & suspense", "mysteries & thrillers", "mystery & thriller",
            "mysteries", "thriller", "thrillers", "suspense", "detective", "detective fiction",
        ),
        "fiction_prose" to setOf("literary fiction", "contemporary fiction", "literary"),
        "horror_mystery" to setOf("horror", "gothic", "horror fiction"),
        "classics" to setOf("classics", "classic literature", "classic"),
        "history" to setOf("history"),
        "adventure" to setOf("action & adventure", "adventure", "action adventure"),
        "science_nonfiction" to setOf("science & engineering", "science & technology", "science"),
        "biography" to setOf("biographies & memoirs", "biography & memoir", "biography", "memoirs", "biographies"),
        "psychology_philosophy" to setOf("philosophy", "psychology", "psychology & mental health"),
        "poetry" to setOf("poetry", "poems"),
        "children" to setOf("children's audiobooks", "children's books", "children", "kids & young adult"),
        "romance" to setOf("romance"),
        "drama_comedy" to setOf("drama", "drama & plays", "plays"),
        "humor" to setOf("comedy & humor", "humor", "comedy", "humour", "humor & satire"),
        "religion" to setOf("religion & spirituality", "religion", "spirituality"),
        "business" to setOf("business", "business & careers", "business & economics", "business & money"),
    )

    private val LABEL_SOURCES = listOf(
        BookSource.AKNINGA,
        BookSource.KNIGAVUHE,
        BookSource.LIBRIVOX,
        BookSource.ABS_SERVER,
        BookSource.LITRES,
    )

    private val tokensByGenre: Map<String, Set<String>> = DiscoveryGenres.ALL.associate { genre ->
        val tokens = linkedSetOf<String>()
        tokens += SYNONYMS[genre.id].orEmpty()
        tokens += genre.id.lowercase(java.util.Locale.ROOT)
        for (src in LABEL_SOURCES) {
            DiscoveryGenres.action(genre.id, src)?.let { tokens += normalize(it) }
            DiscoveryGenres.catalogueLabel(genre.id, src)?.let { tokens += normalize(it) }
        }
        genre.id to tokens.map { normalize(it) }.filter { it.isNotEmpty() }.toSet()
    }

    private fun normalize(raw: String): String =
        raw.trim().lowercase(java.util.Locale.ROOT).replace(Regex("\\s+"), " ")

    fun matchesLabels(
        labels: Collection<String>,
        interestGenreIds: Collection<String>,
    ): Boolean {
        val wanted = interestGenreIds.filter { it.isNotBlank() }.toSet()
        if (wanted.isEmpty()) return true
        val published = labels.map { normalize(it) }.filter { it.isNotEmpty() }.toSet()
        if (published.isEmpty()) return false
        return wanted.any { genreId ->
            val allowed = tokensByGenre[genreId] ?: return@any false
            published.any { it in allowed }
        }
    }

    fun matchesBook(book: Book, interestGenreIds: Collection<String>): Boolean =
        matchesLabels(listOfNotNull(book.genre) + book.genres, interestGenreIds)

    fun matchesListing(listing: ExternalListing, interestGenreIds: Collection<String>): Boolean =
        matchesLabels(listing.genres, interestGenreIds)
}
