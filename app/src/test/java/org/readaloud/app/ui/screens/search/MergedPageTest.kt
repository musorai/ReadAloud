// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoverySort

/**
 * F7.2 page-merge rules in the ViewModel (review round 3, major 5): the
 * appended page is de-duplicated by workKey ACROSS pages and the union is
 * re-sorted under the active facet (each federated page sorts only itself).
 */
class MergedPageTest {

    private fun book(
        id: String,
        title: String,
        source: BookSource = BookSource.LIBRIVOX,
        workKey: String? = null,
        addedAt: Long? = null,
    ) = Book(
        id = id, source = source, title = title, author = "A",
        workKey = workKey, addedAt = addedAt,
    )

    @Test
    fun `appended pages are re-sorted by title across the union`() {
        // Page 1 (sorted in itself) then page 2 (sorted in itself): the union
        // must interleave again under TITLE, not stick page 2 at the bottom.
        val page1 = listOf(book("a", "Banana"), book("b", "Cherry"))
        val page2 = listOf(book("c", "Apple"), book("d", "Date"))
        val merged = mergeAppendedPage(page1, page2, DiscoverySort.TITLE)
        assertEquals(listOf("Apple", "Banana", "Cherry", "Date"), merged.map { it.title })
    }

    @Test
    fun `workKey deduplicates across pages regardless of recording id`() {
        // The same work (verified workKey) seen on page 0 as recording "a"
        // and on page 1 as recording "z" (another source) is ONE entry.
        val page1 = listOf(book("a", "Metamorphosis", workKey = "WK1"))
        val page2 = listOf(
            book("z", "Metamorphosis", source = BookSource.INTERNET_ARCHIVE, workKey = "WK1"),
            book("n", "New Work"),
        )
        val merged = mergeAppendedPage(page1, page2, DiscoverySort.TITLE)
        assertEquals(listOf("Metamorphosis", "New Work"), merged.map { it.title })
        assertEquals(
            "the FIRST (highest-ranked) copy survives the dedupe",
            "a",
            merged.first { it.title == "Metamorphosis" }.id,
        )
    }

    @Test
    fun `recordings without a workKey dedupe by their own identity`() {
        val page1 = listOf(book("a", "Same Title"))
        val page2 = listOf(book("a", "Same Title"), book("b", "Other Title"))
        val merged = mergeAppendedPage(page1, page2, DiscoverySort.RELEVANCE)
        assertEquals(2, merged.size)
    }

    @Test
    fun `the same recording with and without a workKey collapses to one entry`() {
        // Review round 4, item 4: the de-dup key is workKey-ELSE-recording,
        // but the list key is the recording - a copy pair like this survived
        // the old de-dup and crashed Compose with duplicate LazyColumn keys.
        // Dedupe on BOTH identities: the recording match drops it.
        val page1 = listOf(book("a", "Same Recording"))
        val page2 = listOf(book("a", "Same Recording", workKey = "WK1"))
        val merged = mergeAppendedPage(page1, page2, DiscoverySort.TITLE)
        assertEquals(1, merged.size)
        // Either order.
        val reversed = mergeAppendedPage(
            listOf(book("a", "Same Recording", workKey = "WK1")),
            listOf(book("a", "Same Recording")),
            DiscoverySort.TITLE,
        )
        assertEquals(1, reversed.size)
    }

    @Test
    fun `recent sort re-sorts the union by addedAt`() {
        val page1 = listOf(book("a", "Old", addedAt = 100))
        val page2 = listOf(book("b", "Newest", addedAt = 300), book("c", "Middle", addedAt = 200))
        val merged = mergeAppendedPage(page1, page2, DiscoverySort.RECENT)
        assertEquals(listOf("Newest", "Middle", "Old"), merged.map { it.title })
        assertFalse(merged.isEmpty())
    }
}
