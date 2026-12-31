// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.domain.model.ExternalProviderId

class AppleGenreNamesTest {
    @Test
    fun appleShoeboxGenreNamesAreKeptOnListings() {
        val item = """{"type":"audio-books","id":"42","attributes":{
            "name":"A book","artistName":"An author","genreNames":["Fiction","Audiobooks","Sci-Fi & Fantasy"],
            "url":"https://books.apple.com/gb/audiobook/book/id42",
            "userRating":{"value":4.81,"ratingCount":345}}}"""
        val html = """<script id="shoebox-gb-isAudiobook-true-limit-40">{"chartsList":{"data":[$item]}}</script>"""
        val listing = WebsiteRatingFeeds.apple(html, "GB").single()
        assertEquals(listOf("Fiction", "Audiobooks", "Sci-Fi & Fantasy"), listing.genres)
    }
}
