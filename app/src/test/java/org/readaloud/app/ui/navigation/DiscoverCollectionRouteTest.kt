// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.navigation

import java.net.URLDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class DiscoverCollectionRouteTest {

    @Test
    fun canonicalSeriesStartersRouteCarriesMarket() {
        assertEquals(
            "discover/collection/series_starters?market=US",
            Screen.DiscoverCollection.createRoute("series_starters", "US"),
        )
    }

    @Test
    fun collectionIdSpaceUsesPercent20AndRoundTrips() {
        val route = Screen.DiscoverCollection.createRoute("series starters", null)

        assertEquals("discover/collection/series%20starters", route)
        val segment = route.substringAfterLast('/')
        assertFalse(segment.contains('+'))
        assertEquals("series starters", URLDecoder.decode(segment, "UTF-8"))
    }

    @Test
    fun unicodeCollectionIdRoundTripsWithoutAndroidUri() {
        val collectionId = "серия старт"
        val route = Screen.DiscoverCollection.createRoute(collectionId)
        val segment = route.substringAfterLast('/')

        assertFalse(segment.contains('+'))
        assertEquals(collectionId, URLDecoder.decode(segment, "UTF-8"))
    }

    @Test
    fun routePatternDeclaresPathIdAndOptionalMarket() {
        assertEquals(
            "discover/collection/{collectionId}?market={market}",
            Screen.DiscoverCollection.route,
        )
    }
}
