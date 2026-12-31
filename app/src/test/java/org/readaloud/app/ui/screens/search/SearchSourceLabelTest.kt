// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.search

import org.junit.Assert.assertEquals
import org.junit.Test
import org.readaloud.app.R
import org.readaloud.app.domain.model.BookSource

/**
 * Yandex plan Y1.1 (Knigavuhe finding-4 lesson): every BookSource resolves to
 * its own label - no `else` default may stand in for a source. The JVM unit
 * level of the facet-dialog/banner/available-rows e2e coverage.
 */
class SearchSourceLabelTest {

    @Test
    fun `every source resolves to its own label - yandex books included`() {
        assertEquals(R.string.search_source_librivox, sourceLabelRes(BookSource.LIBRIVOX))
        assertEquals(R.string.search_source_akniga, sourceLabelRes(BookSource.AKNINGA))
        assertEquals(R.string.search_source_abs, sourceLabelRes(BookSource.ABS_SERVER))
        assertEquals(R.string.search_source_internet_archive, sourceLabelRes(BookSource.INTERNET_ARCHIVE))
        assertEquals(R.string.search_source_knigavuhe, sourceLabelRes(BookSource.KNIGAVUHE))
        assertEquals(R.string.search_source_yandex_books, sourceLabelRes(BookSource.YANDEX_BOOKS))
    }
}
