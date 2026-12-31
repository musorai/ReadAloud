// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import org.junit.Assert.*
import org.junit.Test
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.RatingScope

class TopRatedFeedsTest {
    @Test fun appleUsesTheAudiobookRatingInTheRequestedStorefront() {
        val item = """{"type":"audio-books","id":"42","attributes":{
            "name":"A book","artistName":"An author","narrator":"A reader",
            "url":"https://books.apple.com/gb/audiobook/book/id42",
            "artwork":{"url":"https://example.org/{w}x{h}.{f}"},
            "userRating":{"value":4.81,"ratingCount":345}}}"""
        val html = """<script id="shoebox-gb-isAudiobook-true-limit-40">
            {"chartsList":{"data":[$item,${item.replace("4.81","0")},${item.replace("345","0")},
                ${item.replace("apple.com","example.org")},${item.replace("audio-books","books")}]}}
            </script>"""
        assertTrue(WebsiteRatingFeeds.apple(html, "US").isEmpty())
        val listing = WebsiteRatingFeeds.apple(html, "GB").single()
        assertEquals(ExternalProviderId.APPLE_BOOKS, listing.provider)
        assertEquals("A reader", listing.narrator)
        assertEquals("https://example.org/400x400.jpg", listing.coverUrl)
        assertEquals(RatingScope.RECORDING, listing.rating!!.scope)
        assertEquals(4.81, listing.rating.score, 0.0)
        assertEquals(345, listing.rating.voteCount)
    }

    @Test fun goodreadsUsesBookRatingsAndIgnoresListVotes() {
        val row = """<tr><td><a class="bookTitle" href="/book/show/42.Book">A book</a>
            <img class="bookCover" src="https://i.gr-assets.com/images/books/42._SY75_.jpg">
            <a class="authorName">An author</a>
            <span class="minirating">4.47 avg rating — 10,000 ratings</span>
            score: 920, and 100 people voted</td></tr>"""
        val html = "<table>$row${row.replace("ratings","votes")}${row.replace("10,000","0")}" +
            "${row.replace("/book/","https://example.org/book/")}</table>"
        val listing = WebsiteRatingFeeds.goodreads(html).single()
        assertEquals(ExternalProviderId.GOODREADS, listing.provider)
        assertEquals("https://i.gr-assets.com/images/books/42._SY600_.jpg", listing.coverUrl)
        assertEquals("https://www.goodreads.com/book/show/42", listing.detailUrl)
        assertEquals(listing.coverUrl, WebsiteRatingFeeds.goodreads(html.replace("_SY75_", "_SX50_")).single().coverUrl)
        assertEquals(RatingScope.WORK, listing.rating!!.scope)
        assertEquals(4.47, listing.rating.score, 0.0)
        assertEquals(10000, listing.rating.voteCount)
        assertNull(listing.narrator)
        assertFalse(listing.provider in ExternalProviderId.searchable)
    }
}
