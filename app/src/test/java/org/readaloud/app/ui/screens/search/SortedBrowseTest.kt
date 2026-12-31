// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.search

import org.junit.Assert.assertEquals
import org.junit.Test
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.BrowseSort

class SortedBrowseTest {

    private fun book(id: String, title: String, author: String) = Book(
        id = id,
        source = BookSource.LIBRIVOX,
        title = title,
        author = author,
    )

    private val books = listOf(
        book("1", "Time", "Olaf Stapledon"),
        book("2", "Aardvark", "Zoe"),
        book("3", "beethoven", "Anna"),
    )

    @Test
    fun `title sort is case-insensitive alphabetical`() {
        assertEquals(
            listOf("2", "3", "1"),
            sortedBrowse(books, BrowseSort.TITLE, queryBlank = true).map { it.id },
        )
    }

    @Test
    fun `author sort uses the author name`() {
        assertEquals(
            listOf("3", "1", "2"),
            sortedBrowse(books, BrowseSort.AUTHOR, queryBlank = true).map { it.id },
        )
    }

    @Test
    fun `newest keeps the feed order`() {
        assertEquals(
            listOf("1", "2", "3"),
            sortedBrowse(books, BrowseSort.NEWEST, queryBlank = true).map { it.id },
        )
    }

    @Test
    fun `active query keeps relevance order`() {
        assertEquals(
            listOf("1", "2", "3"),
            sortedBrowse(books, BrowseSort.TITLE, queryBlank = false).map { it.id },
        )
    }
}