// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import org.junit.Assert.assertEquals
import org.junit.Test
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource

class NewReleasesCurationTest {

    private fun book(id: String, title: String, cover: String?) = Book(
        id = id,
        source = BookSource.LIBRIVOX,
        title = title,
        author = "Author",
        coverUrl = cover,
    )

    @Test
    fun `drops books without cover art`() {
        val out = curateNewReleases(
            listOf(
                book("1", "With Cover", "https://example.org/1.jpg"),
                book("2", "No Cover", null),
                book("3", "Blank Cover", "   "),
            ),
            limit = 10,
        )
        assertEquals(listOf("1"), out.map { it.id })
    }

    @Test
    fun `collapses same-title duplicates case-insensitively`() {
        val out = curateNewReleases(
            listOf(
                book("1", "Reconquista de Mompracem", "https://example.org/1.jpg"),
                book("2", "reconquista de mompracem", "https://example.org/2.jpg"),
                book("3", "Other Title", "https://example.org/3.jpg"),
            ),
            limit = 10,
        )
        assertEquals(listOf("1", "3"), out.map { it.id })
    }

    @Test
    fun `caps at limit and preserves feed order`() {
        val input = (1..60).map { book("$it", "T$it", "https://example.org/$it.jpg") }
        val out = curateNewReleases(input, limit = 50)
        assertEquals(50, out.size)
        assertEquals("1", out.first().id)
        assertEquals("50", out.last().id)
    }
}