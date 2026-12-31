// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SourceChartsRouteTest {

    @Test
    fun createRouteEncodesSourceAndMeasureAndOmitsNulls() {
        assertEquals("discover/source-charts", Screen.SourceCharts.createRoute())
        assertEquals(
            "discover/source-charts?source=apple",
            Screen.SourceCharts.createRoute(source = "apple"),
        )
        val route = Screen.SourceCharts.createRoute(source = "litres", measure = "TOP_RATED")
        assertEquals("discover/source-charts?source=litres&measure=TOP_RATED", route)
        assertFalse(route.contains(' '))
        assertFalse(route.contains('+'))
    }
}
