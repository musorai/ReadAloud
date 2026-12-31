// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

/**
 * Canonical launch genres (discovery design section 1 "Choose your interests").
 * One stable ID per genre, localized labels via `genre_<id>` string resources
 * in BOTH locales, and an explicit provider-action map built from the P0
 * capability matrix (../readaloud-internal-docs/PROVIDER_CAPABILITY_MATRIX.md):
 *
 * - A mapping entry is a provider-specific browse/search action token that the
 *   source's own catalogue honours (akniga section slugs, Knigavuhe genre
 *   slugs, LibriVox verified genre labels, ABS genre names).
 * - A source with NO entry for a genre cannot act on it. `action()` returns
 *   null and the UI never falls back to an unfiltered feed labelled as the
 *   selected genre (design: "Never fall back to an unfiltered feed and label
 *   it as a selected genre").
 * - Yandex, Litres, libro.fm and Internet Archive have explicit zeros in the
 *   capability matrix (`supportsGenreBrowse = false`) and are never mapped.
 *
 * The vocabularies are the fixture-verified ones from [CatalogGenres]; the
 * slugs here must stay a subset of them (enforced by DiscoveryGenresTest).
 */
object DiscoveryGenres {

    /** One canonical genre: stable [id], localized label key, per-source actions. */
    data class DiscoveryGenre(
        val id: String,
        val browseActions: Map<BookSource, String>,
    )

    private val A = BookSource.AKNINGA
    private val K = BookSource.KNIGAVUHE
    private val L = BookSource.LIBRIVOX
    private val S = BookSource.ABS_SERVER

    val ALL: List<DiscoveryGenre> = listOf(
        DiscoveryGenre(
            id = "fantasy_scifi",
            browseActions = mapOf(
                A to "fantasy",
                K to "fantastika",
                L to "Science Fiction",
                S to "Science Fiction & Fantasy",
            ),
        ),
        DiscoveryGenre(
            id = "detective_thriller",
            browseActions = mapOf(A to "detective", K to "detektivy-trillery"),
        ),
        DiscoveryGenre(
            id = "fiction_prose",
            browseActions = mapOf(A to "roman", K to "roman-proza", L to "Literary Fiction"),
        ),
        DiscoveryGenre(
            id = "horror_mystery",
            browseActions = mapOf(A to "uzhasy_mistika", K to "uzhasy-mistika"),
        ),
        DiscoveryGenre(
            id = "classics",
            browseActions = mapOf(A to "classic", K to "klassika", S to "Classics"),
        ),
        DiscoveryGenre(
            id = "history",
            browseActions = mapOf(A to "istoriya", K to "istorija", L to "History"),
        ),
        DiscoveryGenre(
            id = "adventure",
            browseActions = mapOf(A to "priklucheniya", K to "prikljuchenija"),
        ),
        DiscoveryGenre(
            id = "science_nonfiction",
            browseActions = mapOf(
                A to "nauchno_populyarnye",
                K to "nauchno-populjarnoe",
                L to "Science",
            ),
        ),
        DiscoveryGenre(
            id = "biography",
            browseActions = mapOf(
                A to "biography",
                K to "biografii-memuary",
                L to "Biography",
            ),
        ),
        DiscoveryGenre(
            id = "psychology_philosophy",
            browseActions = mapOf(
                A to "psihologiya",
                K to "psikhologija-filosofija",
                L to "Philosophy",
            ),
        ),
        DiscoveryGenre(
            id = "poetry",
            browseActions = mapOf(A to "poeziya", K to "poehzija", L to "Poetry"),
        ),
        DiscoveryGenre(
            id = "children",
            browseActions = mapOf(A to "detskie", K to "dlja-detejj"),
        ),
        DiscoveryGenre(
            id = "romance",
            browseActions = mapOf(L to "Romance"),
        ),
        DiscoveryGenre(
            id = "drama_comedy",
            browseActions = mapOf(L to "Drama"),
        ),
        DiscoveryGenre(
            id = "humor",
            browseActions = mapOf(A to "humor", K to "jumor-satira", L to "Comedy"),
        ),
        DiscoveryGenre(
            id = "religion",
            browseActions = mapOf(A to "religion", K to "religija", L to "Religion"),
        ),
        DiscoveryGenre(
            id = "business",
            browseActions = mapOf(A to "business", K to "biznes"),
        ),
    )

    private val BY_ID: Map<String, DiscoveryGenre> = ALL.associateBy { it.id }

    fun byId(id: String): DiscoveryGenre? = BY_ID[id]

    /**
     * The provider browse action for [genreId] on [source], or null when the
     * source cannot honour the genre (explicit zero — never a silent fallback).
     */
    fun action(genreId: String, source: BookSource): String? =
        byId(genreId)?.browseActions?.get(source)

    /**
     * The published catalogue label for [genreId] on [source], when mapped:
     * akniga/Knigavuhe tokens carry the site's own label; LibriVox/ABS use
     * the action token as the label.
     */
    fun catalogueLabel(genreId: String, source: BookSource): String? = when (source) {
        BookSource.AKNINGA -> action(genreId, source)?.let { token ->
            CatalogGenres.AKNINGA_SECTIONS.firstOrNull { it.first == token }?.second
        }
        BookSource.KNIGAVUHE -> action(genreId, source)?.let { token ->
            CatalogGenres.KNIGAVUHE_GENRES.firstOrNull { it.first == token }?.second
        }
        else -> action(genreId, source)
    }

    /** Stable string-resource key for the localized genre label. */
    fun labelKey(genreId: String): String = "genre_${genreId}"
}
