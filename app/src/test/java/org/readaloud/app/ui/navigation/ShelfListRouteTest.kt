// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.navigation

import java.net.URLDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** Compound Shelf.key values must round-trip as one encoded path argument. */
class ShelfListRouteTest {

    @Test
    fun compoundPopularKeyIsPercentEncodedAndDecodesOnce() {
        val key = "POPULAR:AKNINGA:RATING"
        val route = Screen.ShelfList.createRoute(key)
        assertEquals("shelf-list/POPULAR%3AAKNINGA%3ARATING", route)
        val segment = route.substringAfterLast("/")
        assertFalse(segment.contains(":"))
        assertEquals(key, URLDecoder.decode(segment, "UTF-8"))
    }

    @Test
    fun reservedCharactersInKeyRoundTrip() {
        val key = "SAVED_SEARCH:id with % + spaces/тест"
        val route = Screen.ShelfList.createRoute(key)
        assertFalse(route.substringAfterLast("/").contains("+"))
        assertEquals(key, URLDecoder.decode(route.substringAfterLast("/"), "UTF-8"))
    }

    @Test
    fun simpleEnumKeyKeepsReadableRoute() {
        assertEquals("shelf-list/RECENTLY_AVAILABLE", Screen.ShelfList.createRoute("RECENTLY_AVAILABLE"))
    }
}
