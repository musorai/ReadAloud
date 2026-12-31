// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.abs

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.hilt.EntryPoint
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.readaloud.app.data.remote.RetryInterceptor
import org.readaloud.app.data.remote.akniga.AknigaHttpClient
import org.readaloud.app.data.remote.server.CleartextPolicyInterceptor
import org.readaloud.app.data.remote.knigavuhe.KnigavuheHttpClient
import org.readaloud.app.di.ApiQualified
import org.readaloud.app.di.DownloadQualified
import org.readaloud.app.di.NetworkModule
import org.readaloud.app.testing.CdnRewriteInterceptor

/**
 * The F6.6 HTTP client topology, pinned by the graph itself: ONE bare base
 * client (cleartext policy only, no call timeout), and every derived client with its
 * explicit interceptor set - API (policy + retry + ReadAloud UA + debug logging + per-
 * call timeout), ABS (policy + auth, NO retry), scrapers (policy, own cookie jars, no
 * shared retry, no ReadAloud UA), downloads (policy + UA, no call timeout). A
 * wrong interceptor set breaks akniga (UA), Knigavuhe (retry on challenges) or
 * uploads (retry resends uploads), so this is asserted from the live graph via
 * an EntryPoint (test-class member injection proved unreliable in this
 * project's Hilt test setup).
 */
@HiltAndroidTest
class AbsModuleTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface AbsClientsEntryPoint {
        @AbsQualified
        fun absClient(): OkHttpClient

        fun baseClient(): OkHttpClient

        @ApiQualified
        fun apiClient(): OkHttpClient

        @ApiQualified
        fun apiCallFactory(): okhttp3.Call.Factory

        @DownloadQualified
        fun downloadClient(): OkHttpClient

        fun aknigaClient(): AknigaHttpClient

        fun knigavuheClient(): KnigavuheHttpClient
    }

    @Test
    fun absClientIsDistinctAndCarriesAuthInterceptor() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val entryPoint = EntryPointAccessors.fromApplication(context, AbsClientsEntryPoint::class.java)
        val absClient = entryPoint.absClient()
        val baseClient = entryPoint.baseClient()
        assertNotSame("ABS must not share the bare base OkHttpClient", baseClient, absClient)
        assertTrue(
            "ABS client must carry the auth interceptor",
            absClient.interceptors.any { it is AbsAuthInterceptor },
        )
        assertFalse(
            "base client must not carry the ABS auth interceptor",
            baseClient.interceptors.any { it is AbsAuthInterceptor },
        )
    }

    @Test
    fun baseClientIsBare() {
        val entryPoint = entryPoint()
        val base = entryPoint.baseClient()
        assertEquals(
            "the bare base client carries exactly one cleartext policy interceptor",
            1,
            base.interceptors.size,
        )
        assertTrue(
            "the sole base interceptor is the cleartext policy",
            base.interceptors.single() is CleartextPolicyInterceptor,
        )
        assertEquals("no network interceptors on the base", 0, base.networkInterceptors.size)
        assertEquals(
            "NO call timeout on the base (audio bodies read for as long as they take)",
            0,
            base.callTimeoutMillis,
        )
    }

    @Test
    fun apiClientHasRetryUserAgentDebugLoggingAndTheCallFactoryTimeout() {
        val api = entryPoint().apiClient()
        assertNotSame("derived from the base, not equal to it", entryPoint().baseClient(), api)
        assertTrue(
            "API client carries the RetryInterceptor",
            api.interceptors.any { it is RetryInterceptor },
        )
        assertTrue(
            "API client carries the ReadAloud User-Agent interceptor",
            api.interceptors.any { it is org.readaloud.app.di.NetworkModule.UserAgentInterceptor },
        )
        // Review round 2, major 1: NO timeout interceptor (it could never
        // fire - OkHttp schedules the call timeout before the chain runs);
        // the timeout lives on the call factory instead.
        assertEquals(
            "the call timeout lives on the CALL, not the client",
            0,
            api.callTimeoutMillis,
        )
        // F6.5/S1: the logging interceptor exists ONLY in debug builds.
        val hasLogging = api.interceptors.any { it is okhttp3.logging.HttpLoggingInterceptor }
        assertEquals(org.readaloud.app.BuildConfig.DEBUG, hasLogging)
        assertEquals(
            "the API client retries (an explicit interceptor set)",
            1,
            api.interceptors.count { it is RetryInterceptor },
        )
        // The BEHAVIOUR, from the graph's own call factory: a stalled call
        // through it fails at the configured call timeout (the configured
        // value is the API constant; the mechanism is proven at a test-sized
        // timeout because waiting 30s in a test proves nothing but patience).
        val graphFactory = entryPoint().apiCallFactory()
        assertTrue(
            "the graph factory is the API call factory",
            graphFactory is org.readaloud.app.di.NetworkModule.ApiCallFactory,
        )
        assertEquals(
            30_000L,
            (graphFactory as org.readaloud.app.di.NetworkModule.ApiCallFactory).timeoutMillis,
        )
        val server = okhttp3.mockwebserver.MockWebServer()
        server.enqueue(
            okhttp3.mockwebserver.MockResponse()
                .setBody("slow")
                .setBodyDelay(2, java.util.concurrent.TimeUnit.SECONDS),
        )
        server.start()
        try {
            val fast = org.readaloud.app.di.NetworkModule.ApiCallFactory(api, timeoutMillis = 500)
            val started = android.os.SystemClock.elapsedRealtime()
            try {
                val response = fast.newCall(
                    okhttp3.Request.Builder().url(server.url("/")).build(),
                ).execute()
                response.body?.string() // the timeout fires during the body read
                throw AssertionError("expected the stalled call to time out")
            } catch (e: java.io.IOException) {
                val elapsed = android.os.SystemClock.elapsedRealtime() - started
                assertTrue("the call timeout fired (${elapsed}ms)", elapsed < 5_000)
            }
        } finally {
            try {
                server.shutdown()
            } catch (_: java.io.IOException) {
                // the stalled response's queue may outlive the shutdown budget
            }
        }
    }

    @Test
    fun downloadClientCarriesOnlyTheUserAgent() {
        val downloads = entryPoint().downloadClient()
        assertNotSame(entryPoint().baseClient(), downloads)
        // The TEST graph adds exactly one test-only interceptor after the
        // production set: the knigavuhe.org CDN rewrite of FakeNetworkModule
        // (CdnRewriteTarget routes a rotation test's CDN-shaped URL to the
        // test's MockWebServer). Production adds the policy and User-Agent.
        val hasCdnRewrite = downloads.interceptors.any { it is CdnRewriteInterceptor }
        assertEquals(
            "downloads carry the policy and UA plus (in tests) the CDN rewrite",
            2 + if (hasCdnRewrite) 1 else 0,
            downloads.interceptors.size,
        )
        assertEquals(
            "the download client carries exactly one cleartext policy",
            1,
            downloads.interceptors.count { it is CleartextPolicyInterceptor },
        )
        assertEquals(
            "the download client carries exactly one production User-Agent interceptor",
            1,
            downloads.interceptors.count { it is org.readaloud.app.di.NetworkModule.UserAgentInterceptor },
        )
        assertEquals(
            "the test-only CDN rewrite is conditional",
            if (hasCdnRewrite) 1 else 0,
            downloads.interceptors.count { it is CdnRewriteInterceptor },
        )
        downloads.interceptors.forEach { interceptor ->
            assertTrue(
                "only the policy, User-Agent and test CDN rewrite are allowed (found $interceptor)",
                interceptor is CleartextPolicyInterceptor ||
                    interceptor is org.readaloud.app.di.NetworkModule.UserAgentInterceptor ||
                    interceptor is CdnRewriteInterceptor,
            )
        }
        assertEquals(
            "no retry on downloads (a resumed Range request must not restart)",
            0,
            downloads.interceptors.count { it is RetryInterceptor },
        )
        assertEquals(
            "NO call timeout on downloads (OkHttp's call timeout covers the whole body)",
            0,
            downloads.callTimeoutMillis,
        )
    }

    @Test
    fun absClientHasNoRetryAndNoCallTimeout() {
        val abs = entryPoint().absClient()
        assertEquals(
            "ABS carries exactly the cleartext policy and auth interceptor",
            2,
            abs.interceptors.size,
        )
        assertEquals(
            "ABS carries exactly one cleartext policy",
            1,
            abs.interceptors.count { it is CleartextPolicyInterceptor },
        )
        assertEquals(
            "ABS carries exactly one auth interceptor",
            1,
            abs.interceptors.count { it is AbsAuthInterceptor },
        )
        assertEquals("ABS carries no retry interceptor", 0, abs.interceptors.count { it is RetryInterceptor })
        assertEquals("no call timeout on ABS (uploads)", 0, abs.callTimeoutMillis)
    }

    @Test
    fun scraperClientsDeriveFromTheBaseWithTheirOwnCookieJarAndNoRetry() {
        val entry = entryPoint()
        val base = entry.baseClient()
        val akniga = entry.aknigaClient().client
        val knigavuhe = entry.knigavuheClient().client
        for (scraper in listOf("akniga" to akniga, "knigavuhe" to knigavuhe)) {
            val (name, client) = scraper
            assertNotSame("$name derives from the bare base", base, client)
            assertTrue(
                "$name has its own cookie jar",
                client.cookieJar != base.cookieJar,
            )
            assertEquals(
                "$name carries exactly the cleartext policy (no shared retry, no ReadAloud UA -" +
                    " the browser UA goes on every request)",
                1,
                client.interceptors.size,
            )
            assertTrue(
                "$name has exactly one cleartext policy interceptor",
                client.interceptors.single() is CleartextPolicyInterceptor,
            )
            assertEquals("$name has no retry", 0, client.interceptors.count { it is RetryInterceptor })
            assertEquals(
                "$name has no ReadAloud User-Agent interceptor",
                0,
                client.interceptors.count { it is org.readaloud.app.di.NetworkModule.UserAgentInterceptor },
            )
            assertEquals(
                "$name has no ABS auth interceptor",
                0,
                client.interceptors.count { it is AbsAuthInterceptor },
            )
            assertEquals("$name has no client-wide call timeout", 0, client.callTimeoutMillis)
        }
        assertNotSame(
            "the scrapers never share a cookie jar (F5.5)",
            akniga.cookieJar,
            knigavuhe.cookieJar,
        )
        // No client is another: four distinct derived clients + the base.
        val all = listOf(
            base, entry.apiClient(), entry.downloadClient(), entry.absClient(), akniga, knigavuhe,
        )
        assertEquals("every client is a distinct instance", all.size, all.toSet().size)
    }

    @Test
    fun noClientCarriesAbsAuthExceptAbs() {
        val entry = entryPoint()
        for (client in listOf(entry.baseClient(), entry.apiClient(), entry.downloadClient())) {
            assertTrue(
                "only the ABS client authenticates",
                client.interceptors.none { it is AbsAuthInterceptor },
            )
        }
    }

    private fun entryPoint(): AbsClientsEntryPoint {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        return EntryPointAccessors.fromApplication(context, AbsClientsEntryPoint::class.java)
    }
}
