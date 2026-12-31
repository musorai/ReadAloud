// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.discovery

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.data.repository.LiveRatingLookup
import org.readaloud.app.domain.model.AttributedRating
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.RatingScope
import org.readaloud.app.domain.model.SourceRatingEntry

class CardRatingEnrichmentTest {

    private fun book(id: String, title: String, author: String, source: BookSource = BookSource.LIBRIVOX, lang: String? = "en") = Book(
        id = id, source = source, title = title, author = author, narrator = "LibriVox Reader",
        language = lang,
    )

    private fun workEntry(title: String, author: String, score: Double = 4.6, votes: Int = 1500) = SourceRatingEntry(
        providerId = "AUDIBLE", storefront = "US", label = "Audible US",
        rating = AttributedRating("Audible", score, 5.0, votes, RatingScope.WORK),
        title = title, author = author, language = "en", detailUrl = "https://www.audible.com/pd/B000000001",
        narrator = "Audible Narrator", listingId = "B000000001",
    )

    private class FakeWorkLookup(
        val byTitle: MutableMap<String, SourceRatingEntry?> = mutableMapOf(),
        val calls: MutableList<String> = mutableListOf(),
        val failOn: MutableSet<String> = mutableSetOf(),
    ) : LiveRatingLookup {
        override suspend fun audibleRatingsByAsins(storefront: String, asins: List<String>): List<SourceRatingEntry> = emptyList()
        override suspend fun litresRatingById(id: Long): SourceRatingEntry? = null
        override suspend fun audibleWorkRatingByTitle(title: String, author: String?, storefront: String): SourceRatingEntry? {
            calls += title
            if (title in failOn) throw java.io.IOException("network down")
            return byTitle[title]
        }
    }

    @Test
    fun ratingIndexResolvesWorkEntriesForOpenRecordingsWithBookRatingScope() {
        val index = RatingIndex.build(listOf(workEntry("Frankenstein", "Mary Shelley")))
        val lv = book("1", "Frankenstein", "Mary Shelley", lang = null)
        val resolved = index.resolveBook(lv)
        assertNotNull(resolved)
        assertEquals(RatingScope.WORK, resolved!!.scope)
        assertEquals(4.6, resolved.display.score, 0.001)

        assertNull(index.resolveBook(book("2", "Frankenstein", "Different Author", lang = null)))
        assertNull(index.resolveBook(book("3", "Frankenstein", "Mary Shelley", lang = "ru")))
    }

    @Test
    fun enricherOnlyLooksUpUnresolvedPublicBooksWithStrictAuthorAndRespectsBounds() = runTest {
        val lookup = FakeWorkLookup()
        val alreadyRated = book("native", "Already Rated", "Author A")
        val index = RatingIndex.build(listOf(workEntry("Already Rated", "Author A", score = 4.9)))
        val absBook = book("abs", "Private Abs Title", "Author B", source = BookSource.ABS_SERVER)
        val ytBook = book("yt", "Youtube Title", "Author C", source = BookSource.YOUTUBE)
        val noAuthor = book("na", "No Author", "")
        val target = book("t", "Target Novel", "Target Author")
        val failing = book("f", "Failing Novel", "Fail Author")
        lookup.byTitle["Target Novel"] = workEntry("Target Novel", "Target Author")
        lookup.failOn += "Failing Novel"

        val many = (1..40).map { book("m$it", "Bulk $it", "Bulk Author $it") }
        val result = resolveMissingCardWorkRatings(
            books = listOf(alreadyRated, absBook, ytBook, noAuthor, target, failing) + many,
            index = index,
            lookup = lookup,
            market = "US",
            audibleAllowed = true,
            limit = 10,
        )
        assertEquals(listOf("Target Novel", "Target Novel").size - 1, result.size)
        assertEquals(10, lookup.calls.size)
        assertTrue("Private Abs Title" !in lookup.calls)
        assertTrue("Youtube Title" !in lookup.calls)
        assertTrue("Already Rated" !in lookup.calls)
        assertTrue("No Author" !in lookup.calls)
        assertTrue(result.all { it.rating.scope == RatingScope.WORK })
    }

    @Test
    fun enricherDisabledProviderIssuesZeroCalls() = runTest {
        val lookup = FakeWorkLookup()
        val out = resolveMissingCardWorkRatings(
            books = listOf(book("1", "Some Book", "Some Author")),
            index = RatingIndex.empty(),
            lookup = lookup,
            market = "US",
            audibleAllowed = false,
        )
        assertTrue(out.isEmpty())
        assertTrue(lookup.calls.isEmpty())
    }
}
