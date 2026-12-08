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
import org.readaloud.app.data.remote.knigavuhe.KnigavuheHttpClient
import org.readaloud.app.di.ApiQualified
import org.readaloud.app.di.DownloadQualified
import org.readaloud.app.di.NetworkModule
import org.readaloud.app.testing.CdnRewriteInterceptor

/**
 * The F6.6 HTTP client topology, pinned by the graph itself: ONE bare base
 * client (no interceptors, no call timeout), and every derived client with its
 * explicit interceptor set - API (retry + ReadAloud UA + debug logging + per-
 * call timeout), ABS (auth only, NO retry), scrapers (own cookie jars, no
 * shared retry, no ReadAloud UA), downloads (UA only, no call timeout). A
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
            "the bare base client carries NO interceptors (F6.6)",
            0,
            base.interceptors.size,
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
        // test's MockWebServer). Production adds the User-Agent only.
        assertEquals(
            "downloads carry the UA plus (in tests) the CDN rewrite",
            1 + if (downloads.interceptors.any { it is CdnRewriteInterceptor }) 1 else 0,
            downloads.interceptors.size,
        )
        assertTrue(
            "the download client carries the production User-Agent interceptor",
            downloads.interceptors.any { it is org.readaloud.app.di.NetworkModule.UserAgentInterceptor },
        )
        downloads.interceptors.filterNot { it is CdnRewriteInterceptor }.forEach { interceptor ->
            assertTrue(
                "every non-test interceptor is the User-Agent (found $interceptor)",
                interceptor is org.readaloud.app.di.NetworkModule.UserAgentInterceptor,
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
            "ABS carries the auth interceptor ONLY",
            1,
            abs.interceptors.size,
        )
        assertTrue(
            "the one ABS interceptor is the auth interceptor",
            abs.interceptors[0] is AbsAuthInterceptor,
        )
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
                "$name carries NO interceptors (no shared retry, no ReadAloud UA -" +
                    " the browser UA goes on every request)",
                0,
                client.interceptors.size,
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
