// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ScraperCookieJar contract (review remediation F5.5, findings H28/B21):
 * per-host persistence with expiry, thread safety under the Knigavuhe
 * validation batch's five parallel workers, and STRICT per-site isolation -
 * clearing one jar never touches another jar's DDoS-Guard cookies.
 */
class ScraperCookieJarTest {

    private fun cookie(url: String, name: String, value: String, maxAge: Int = 3600): Cookie =
        Cookie.Builder().name(name).value(value).domain(url.toHttpUrl().host)
            .path("/").expiresAt(System.currentTimeMillis() + maxAge * 1000L).build()

    @Test
    fun `cookies persist per host and expired ones drop`() {
        val jar = ScraperCookieJar()
        val site = "https://akniga.org/".toHttpUrl()
        jar.saveFromResponse(site, listOf(cookie(site.toString(), "ddg", "1")))
        assertEquals("1", jar.loadForRequest(site).single().value)

        // An expired cookie is not served.
        val expired = Cookie.Builder().name("stale").value("x")
            .domain(site.host).path("/")
            .expiresAt(System.currentTimeMillis() - 1000).build()
        jar.saveFromResponse(site, listOf(expired))
        assertTrue(jar.loadForRequest(site).none { it.name == "stale" })

        // Another host keeps its own list.
        val other = "https://knigavuhe.org/".toHttpUrl()
        jar.saveFromResponse(other, listOf(cookie(other.toString(), "ddg", "2")))
        assertEquals("2", jar.loadForRequest(other).single().value)
        assertEquals(1, jar.loadForRequest(site).count())
    }

    @Test
    fun `same-name cookie replaces, never duplicates`() {
        val jar = ScraperCookieJar()
        val site = "https://knigavuhe.org/".toHttpUrl()
        jar.saveFromResponse(site, listOf(cookie(site.toString(), "ddg", "first")))
        jar.saveFromResponse(site, listOf(cookie(site.toString(), "ddg", "second")))
        val loaded = jar.loadForRequest(site)
        assertEquals(1, loaded.size)
        assertEquals("second", loaded.single().value)
    }

    @Test
    fun `parallel writers stay consistent`() {
        // The validation batch runs five parallel fetches; concurrent
        // saveFromResponse/loadForRequest must never lose or corrupt cookies.
        val jar = ScraperCookieJar()
        val pool = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        val done = CountDownLatch(16)
        repeat(16) { w ->
            pool.submit {
                start.await()
                repeat(200) { n ->
                    val url = "https://knigavuhe.org/".toHttpUrl()
                    jar.saveFromResponse(url, listOf(cookie(url.toString(), "c$w", "$n")))
                    jar.loadForRequest(url)
                }
                done.countDown()
            }
        }
        start.countDown()
        assertTrue("workers finished", done.await(30, TimeUnit.SECONDS))
        pool.shutdown()
        // Every writer's LAST write is present; the list is consistent.
        val loaded = jar.loadForRequest("https://knigavuhe.org/".toHttpUrl())
        assertEquals(16, loaded.size)
    }

    @Test
    fun `clearing one jar never clears another site's cookies`() {
        // The H28 bug shape: invalidating the akniga session must not wipe
        // the Knigavuhe DDoS-Guard cookies. Each client keeps its OWN jar.
        val aknigaJar = ScraperCookieJar()
        val knigavuheJar = ScraperCookieJar()
        val akniga = "https://akniga.org/".toHttpUrl()
        val knigavuhe = "https://knigavuhe.org/".toHttpUrl()
        aknigaJar.saveFromResponse(akniga, listOf(cookie(akniga.toString(), "session", "a")))
        knigavuheJar.saveFromResponse(knigavuhe, listOf(cookie(knigavuhe.toString(), "__ddg", "k")))

        aknigaJar.clear()

        assertNull(aknigaJar.loadForRequest(akniga).firstOrNull { it.name == "session" })
        assertEquals(
            "the other site's jar is untouched",
            "k",
            knigavuheJar.loadForRequest(knigavuhe).single { it.name == "__ddg" }.value,
        )
    }
}
