// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test

class InterestGenreMatcherTest {

    @Test
    fun comedyAudiobookDoesNotMatchFantasyInterests() {
        val comedyLabels = listOf("Audiobooks", "Arts & Entertainment", "Comedy & Humor")
        assertFalse(InterestGenreMatcher.matchesLabels(comedyLabels, listOf("fantasy_scifi")))
        assertTrue(InterestGenreMatcher.matchesLabels(comedyLabels, listOf("humor")))
    }

    @Test
    fun appleSciFiMysteryLabelsMatchSciFiAndDetectiveButNotHumorOrGenericFiction() {
        val labels = listOf("Fiction", "Audiobooks", "Mysteries & Thrillers", "Sci-Fi & Fantasy")
        assertTrue(InterestGenreMatcher.matchesLabels(labels, listOf("fantasy_scifi")))
        assertTrue(InterestGenreMatcher.matchesLabels(labels, listOf("detective_thriller")))
        assertFalse(InterestGenreMatcher.matchesLabels(labels, listOf("humor")))
        assertFalse(InterestGenreMatcher.matchesLabels(labels, listOf("fiction_prose")))
        assertFalse(InterestGenreMatcher.matchesLabels(labels, listOf("children")))
    }

    @Test
    fun sourceCatalogueLabelsMatchCanonicalGenresIncludingRussian() {
        val knigavuheFantasy = DiscoveryGenres.catalogueLabel("fantasy_scifi", BookSource.KNIGAVUHE)!!
        val aknigaFantasy = DiscoveryGenres.catalogueLabel("fantasy_scifi", BookSource.AKNINGA)!!
        assertTrue(InterestGenreMatcher.matchesLabels(listOf(knigavuheFantasy), listOf("fantasy_scifi")))
        assertTrue(InterestGenreMatcher.matchesLabels(listOf(aknigaFantasy), listOf("fantasy_scifi")))
        assertFalse(InterestGenreMatcher.matchesLabels(listOf(knigavuheFantasy), listOf("biography")))
    }

    @Test
    fun emptyInterestsMatchAllAndNonEmptyInterestsRequirePublishedGenreLabels() {
        assertTrue(InterestGenreMatcher.matchesLabels(emptyList(), emptyList()))
        assertFalse(InterestGenreMatcher.matchesLabels(emptyList(), listOf("fantasy_scifi")))
    }

    @Test
    fun bookAndExternalListingConveniencesUseTheirGenreFields() {
        val book = Book(
            id = "b1",
            source = BookSource.LIBRIVOX,
            title = "Some Classic",
            author = "Author",
            genres = listOf("Science Fiction"),
        )
        assertTrue(InterestGenreMatcher.matchesBook(book, listOf("fantasy_scifi")))
        assertFalse(InterestGenreMatcher.matchesBook(book, listOf("romance")))

        val listing = ExternalListing(
            provider = ExternalProviderId.AUDIBLE,
            storefront = "US",
            listingId = "B000000001",
            title = "French & Saunders",
            author = "Dawn French",
            narrator = null,
            coverUrl = null,
            detailUrl = "https://www.audible.com/pd/B000000001",
            price = null,
            currency = null,
            rating = null,
            language = "en",
            genres = listOf("Comedy & Humor", "Biographies & Memoirs"),
        )
        assertFalse(InterestGenreMatcher.matchesListing(listing, listOf("fantasy_scifi")))
        assertTrue(InterestGenreMatcher.matchesListing(listing, listOf("biography")))
    }

    @Test
    fun verifiedAudibleCategoryIdsExistForInterestGenres() {
        assertEquals("18580606011", InterestGenreMatcher.audibleCategoryId("fantasy_scifi"))
        assertEquals("24427740011", InterestGenreMatcher.audibleCategoryId("humor"))
        assertEquals("18574449011", InterestGenreMatcher.audibleCategoryId("classics"))
        assertEquals("18580606011", InterestGenreMatcher.audibleCategoryId("fantasy_scifi"))
    }
}
