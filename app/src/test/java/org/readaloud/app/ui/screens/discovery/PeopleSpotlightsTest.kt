// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.discovery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.ExternalListing
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.ui.components.monogramOf

class PeopleSpotlightsTest {

    @Test
    fun monogramUsesInitialsForMultipleWordsAndTwoLettersForOneWord() {
        assertEquals("MD", monogramOf("Matt Dinniman"))
        assertEquals("DU", monogramOf("Dune"))
        assertEquals("?", monogramOf("   "))
        assertEquals("?", monogramOf(""))
    }

    @Test
    fun audibleDuplicatesAreCountedOnceAndNamesAreTrimmedAndNormalized() {
        val listings = listOf(
            listing("a1", author = "  Matt   Dinniman ", narrator = "Narrator One", cover = "cover-1"),
            listing("a2", author = "matt dinniman", narrator = "Narrator One", cover = "cover-2"),
            listing("a3", author = "Matt Dinniman", narrator = "Narrator One", cover = "cover-3"),
            listing("a2", author = "Matt Dinniman", narrator = "Narrator One", cover = "duplicate-cover"),
        )

        val result = buildPeopleSpotlights(
            audibleListings = listings,
            appleListings = emptyList(),
            litresBooks = emptyList(),
            poolLabels = mapOf("audible" to "Audible US"),
        )

        assertEquals(2, result.size)
        val author = result.single { it.role == PeopleRole.AUTHOR }
        assertEquals("Matt   Dinniman", author.displayName)
        assertEquals(3, author.itemCount)
        assertEquals("Audible US", author.poolLabel)
        assertEquals(author.displayName, author.queryName)
        assertEquals(listOf("cover-1", "cover-2", "cover-3"), author.miniCovers)
        val narrator = result.single { it.role == PeopleRole.NARRATOR }
        assertEquals(3, narrator.itemCount)
        assertEquals(listOf("cover-1", "cover-2", "cover-3"), narrator.miniCovers)
    }

    @Test
    fun appleAndLitresPoolsAlsoDedupeTheirOwnItemIds() {
        val apple = buildPeopleSpotlights(
            audibleListings = emptyList(),
            appleListings = listOf(
                listing("p1", provider = ExternalProviderId.APPLE_BOOKS, author = "Apple Author", cover = "apple-1"),
                listing("p2", provider = ExternalProviderId.APPLE_BOOKS, author = "Apple Author", cover = "apple-2"),
                listing("p2", provider = ExternalProviderId.APPLE_BOOKS, author = "Apple Author", cover = "apple-duplicate"),
            ),
            litresBooks = emptyList(),
            poolLabels = emptyMap(),
        ).single()
        assertEquals(2, apple.itemCount)
        assertEquals("Apple Books", apple.poolLabel)
        assertEquals(listOf("apple-1", "apple-2"), apple.miniCovers)

        val litres = buildPeopleSpotlights(
            audibleListings = emptyList(),
            appleListings = emptyList(),
            litresBooks = listOf(
                book("l1", author = "Litres Author", cover = "litres-1"),
                book("l2", author = "Litres Author", cover = "litres-2"),
                book("l2", author = "Litres Author", cover = "litres-duplicate"),
            ),
            poolLabels = emptyMap(),
        ).single()
        assertEquals(2, litres.itemCount)
        assertEquals("Litres", litres.poolLabel)
        assertEquals(listOf("litres-1", "litres-2"), litres.miniCovers)
    }

    @Test
    fun coversAreDistinctNonBlankCappedAtThreeAndOnlyComeFromTheSelectedGroup() {
        val groupCovers = listOf("cover-1", "cover-2", "cover-3", "cover-4")
        val listings = groupCovers.mapIndexed { index, cover ->
            listing("a$index", author = "Selected Author", narrator = null, cover = cover)
        } + listOf(
            listing("duplicate-cover", author = "Selected Author", narrator = null, cover = "cover-2"),
            listing("blank-cover", author = "Selected Author", narrator = null, cover = "  "),
            listing("other", author = "Other Author", narrator = null, cover = "other-cover"),
            listing("other-2", author = "Other Author", narrator = null, cover = "other-cover-2"),
            listing("other-3", author = "Other Author", narrator = null, cover = "other-cover-3"),
        )

        val result = buildPeopleSpotlights(
            audibleListings = listings,
            appleListings = emptyList(),
            litresBooks = emptyList(),
            poolLabels = emptyMap(),
        )
        val selected = result.single { it.displayName == "Selected Author" }

        assertEquals(6, selected.itemCount)
        assertEquals(listOf("cover-1", "cover-2", "cover-3"), selected.miniCovers)
        assertEquals(selected.miniCovers.distinct().size, selected.miniCovers.size)
        assertTrue(selected.miniCovers.size <= 3)
        assertTrue(groupCovers.containsAll(selected.miniCovers))
        assertTrue(selected.miniCovers.none { it.startsWith("other") })
    }

    @Test
    fun selectionPrefersItemCountThenNameAndIsIndependentOfInputOrder() {
        val listings = buildList {
            addAll(group("z", "Zed Author", 4, "Narrator Z"))
            addAll(group("b", "Beta Author", 3, "Narrator B"))
            addAll(group("a", "Alpha Author", 3, "Narrator A"))
        }
        val forward = buildPeopleSpotlights(listings, emptyList(), emptyList(), emptyMap())
        val reversed = buildPeopleSpotlights(listings.reversed(), emptyList(), emptyList(), emptyMap())

        assertEquals(listOf(PeopleRole.AUTHOR, PeopleRole.NARRATOR), forward.map { it.role })
        assertEquals("Zed Author", forward[0].displayName)
        assertEquals(4, forward[0].itemCount)
        assertEquals("Narrator Z", forward[1].displayName)
        assertEquals(forward.map { it.role to it.displayName }, reversed.map { it.role to it.displayName })
        assertEquals(forward.map { it.itemCount }, reversed.map { it.itemCount })

        val tiedOnly = listings.filter { it.author != "Zed Author" }
        val tied = buildPeopleSpotlights(tiedOnly, emptyList(), emptyList(), emptyMap())
        assertEquals("Alpha Author", tied.single { it.role == PeopleRole.AUTHOR }.displayName)
        assertEquals("Narrator A", tied.single { it.role == PeopleRole.NARRATOR }.displayName)
    }

    @Test
    fun maxPerRoleTakesTheNextDeterministicallySortedCandidate() {
        val listings = group("b", "Beta Author", 3, null) + group("a", "Alpha Author", 3, null)

        val result = buildPeopleSpotlights(
            audibleListings = listings,
            appleListings = emptyList(),
            litresBooks = emptyList(),
            poolLabels = emptyMap(),
            maxPerRole = 2,
        )

        assertEquals(listOf("Alpha Author", "Beta Author"), result.map { it.displayName })
    }

    @Test
    fun twoItemGroupUsesFallbackButOneSharedCoverCannotQualify() {
        val fallback = buildPeopleSpotlights(
            audibleListings = group("f", "Fallback Author", 2, null),
            appleListings = emptyList(),
            litresBooks = emptyList(),
            poolLabels = emptyMap(),
        ).single()
        assertEquals(2, fallback.itemCount)
        assertEquals(2, fallback.miniCovers.size)

        val sharedCover = buildPeopleSpotlights(
            audibleListings = listOf(
                listing("s1", author = "Shared Cover", narrator = null, cover = "same-cover"),
                listing("s2", author = "Shared Cover", narrator = null, cover = "same-cover"),
            ),
            appleListings = emptyList(),
            litresBooks = emptyList(),
            poolLabels = emptyMap(),
        )
        assertTrue(sharedCover.isEmpty())
    }

    @Test
    fun emptyAndUnusableInputsProduceNoSpotlights() {
        assertTrue(buildPeopleSpotlights(emptyList(), emptyList(), emptyList(), emptyMap()).isEmpty())
        assertTrue(
            buildPeopleSpotlights(
                audibleListings = listOf(
                    listing("blank", author = " ", narrator = null, cover = null),
                    listing("single", author = "Single Item", narrator = null, cover = "single-cover"),
                ),
                appleListings = emptyList(),
                litresBooks = emptyList(),
                poolLabels = emptyMap(),
            ).isEmpty(),
        )
    }

    private fun group(
        idPrefix: String,
        author: String,
        count: Int,
        narrator: String?,
    ): List<ExternalListing> = (1..count).map { index ->
        listing(
            id = "$idPrefix$index",
            author = author,
            narrator = narrator,
            cover = "$idPrefix-cover-$index",
        )
    }

    private fun listing(
        id: String,
        provider: ExternalProviderId = ExternalProviderId.AUDIBLE,
        author: String? = "Author",
        narrator: String? = null,
        cover: String? = null,
    ) = ExternalListing(
        provider = provider,
        storefront = "US",
        listingId = id,
        title = "Title $id",
        author = author,
        narrator = narrator,
        coverUrl = cover,
        detailUrl = "https://example.com/$id",
        price = null,
        currency = null,
        rating = null,
        language = "en",
    )

    private fun book(
        id: String,
        author: String,
        narrator: String? = null,
        cover: String? = null,
    ) = Book(
        id = id,
        source = BookSource.LITRES,
        title = "Title $id",
        author = author,
        narrator = narrator,
        coverUrl = cover,
    )
}
