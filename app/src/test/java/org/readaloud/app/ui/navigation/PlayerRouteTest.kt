// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.navigation

import java.net.URLDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Player route round trip (F2 review finding 1): the chapter id is
 * percent-encoded for the QUERY segment - URLEncoder's space-as-'+' is a form
 * convention that Navigation's decoding does not reverse, so an Internet
 * Archive chapter id with spaces used to miss and Resume played chapter 1 at
 * chapter N's position. Navigation decodes query values by percent-decoding
 * only, which [URLDecoder] reproduces as long as the value carries no '+'.
 */
class PlayerRouteTest {

    private fun queryValue(route: String): String {
        val query = route.substringAfter("?")
        val pair = query.split("&").first { it.startsWith("chapterId=") }
        return URLDecoder.decode(pair.removePrefix("chapterId="), "UTF-8")
    }

    @Test
    fun chapterIdWithSpaceRoundTrips() {
        val route = Screen.Player.createRoute(
            bookId = "ia-book",
            source = "INTERNET_ARCHIVE",
            chapterId = "Chapter 1 read aloud",
            positionMs = 42_000,
            play = true,
        )
        assertFalse("URLEncoder's '+' must not leak into the route", route.contains("+"))
        assertEquals("Chapter 1 read aloud", queryValue(route))
    }

    @Test
    fun chapterIdWithReservedCharactersRoundTrips() {
        val id = "weird&id=1?x%20y"
        val route = Screen.Player.createRoute("b", "INTERNET_ARCHIVE", id, -1L, play = true)
        assertEquals(id, queryValue(route))
    }

    @Test
    fun recordingIdRoundTripsInAResumeRoute() {
        val id = "Тест+50% / Часть 1"
        val route = Screen.Player.createRoute(id, "LIBRIVOX", play = true, resumeRecording = true)
        val path = route.substringBefore("?").split("/")
        assertEquals(3, path.size)
        assertFalse(path[1].contains("+"))
        assertEquals(id, URLDecoder.decode(path[1], "UTF-8"))
        assertTrue(route.endsWith("&play=true&resumeRecording=true"))
    }

    @Test
    fun plainRouteOmitsTheQueryWhenThereIsNoRequest() {
        val route = Screen.Player.createRoute("b", "LIBRIVOX")
        assertFalse(route.contains("?"))
    }

    @Test
    fun requestRouteCarriesPositionAndPlay() {
        val route = Screen.Player.createRoute("b", "LIBRIVOX", "ch1", 1_500L, play = true)
        assertTrue(route.endsWith("chapterId=ch1&positionMs=1500&play=true"))
    }
}
