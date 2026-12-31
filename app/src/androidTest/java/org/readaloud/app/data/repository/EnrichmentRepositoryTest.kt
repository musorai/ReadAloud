// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.data.local.db.ReadAloudDatabase
import org.readaloud.app.data.remote.enrichment.OpenLibraryApi
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.EnrichmentConfidence
import org.readaloud.app.testing.FakeHolder
import retrofit2.Retrofit

/**
 * Task 16.1 acceptance: opt-in gating (default off means no request ever),
 * exact matches link the work identity with provenance, ambiguous matches
 * stay unlinked, cached results end the lookup, failures are never cached,
 * and the query carries only bibliographic data (no private ids).
 */
@RunWith(AndroidJUnit4::class)
class EnrichmentRepositoryTest {

    private lateinit var server: MockWebServer
    private lateinit var database: ReadAloudDatabase
    private lateinit var repository: EnrichmentRepositoryImpl

    private val requestPaths = mutableListOf<String>()

    @Before
    fun setup() {
        FakeHolder.reset()
        server = MockWebServer()
        server.start()
        requestPaths.clear()
        database = Room.inMemoryDatabaseBuilder(
            InstrumentationRegistry.getInstrumentation().targetContext,
            ReadAloudDatabase::class.java,
        ).allowMainThreadQueries().build()
        val json = Json { ignoreUnknownKeys = true }
        val api = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(OkHttpClient.Builder().build())
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(OpenLibraryApi::class.java)
        repository = EnrichmentRepositoryImpl(api, database.enrichmentDao(), FakeHolder.settingsRepository, Long.MAX_VALUE)
    }

    @After
    fun teardown() = server.shutdown()

    private fun book(id: String = "secret-id-123", author: String = "Franz Kafka") = Book(
        id = id,
        source = BookSource.LIBRIVOX,
        title = "Metamorphosis",
        author = author,
    )

    private fun enableEnrichment() {
        FakeHolder.settingsRepository.state.value = AppSettings(enrichmentEnabled = true)
    }

    /** Recorded live 2026-12-06: a fuzzy match first, the exact work second. */
    private val exactResponse = """
        {"numFound":2,"docs":[
          {"key":"/works/OL28089814W","title":"Metamorphosis Annotated","first_publish_year":2020,"author_name":["Franz Kafka"]},
          {"key":"/works/OL40762735W","title":"Metamorphosis","first_publish_year":1915,"author_name":["Franz Kafka"]}
        ]}
    """.trimIndent()

    @Test
    fun disabledByDefaultMakesNoRequest() = runTest {
        server.enqueue(MockResponse().setBody(exactResponse))
        val result = repository.lookup(book())
        assertNull(result)
        // No request was made: the queued response stays unconsumed.
        val request = server.takeRequest(1, java.util.concurrent.TimeUnit.SECONDS)
        assertNull("enrichment must not query while disabled", request)
    }

    @Test
    fun enabledExactMatchLinksTheWorkWithProvenance() = runTest {
        enableEnrichment()
        server.enqueue(MockResponse().setBody(exactResponse).setHeader("Content-Type", "application/json"))
        val result = repository.lookup(book())
        assertTrue(result != null)
        assertEquals("OL40762735W", result?.workKey)
        assertEquals(EnrichmentConfidence.EXACT, result?.confidence)
        assertEquals("openlibrary", result?.source)
        assertTrue(result!!.verifiedAt > 0)
        // Provenance is cached with the result.
        val cached = database.enrichmentDao().get("LIBRIVOX:secret-id-123")
        assertTrue(cached != null)
        assertEquals("OL40762735W", cached?.workKey)
    }

    @Test
    fun ambiguousMatchStaysUnlinkedAndIsCached() = runTest {
        server.enqueue(
            MockResponse()
                .setBody(
                    """{"numFound":1,"docs":[{"key":"/works/OL9W","title":"Something Else","first_publish_year":1990}]}""",
                )
                .setHeader("Content-Type", "application/json"),
        )
        enableEnrichment()
        val result = repository.lookup(book())
        assertTrue(result != null)
        assertNull("ambiguous matches never link", result?.workKey)
        assertEquals(EnrichmentConfidence.AMBIGUOUS, result?.confidence)

        // The cached (unlinked) record ends the lookup; no second request.
        val again = repository.lookup(book())
        assertEquals(EnrichmentConfidence.AMBIGUOUS, again?.confidence)
        assertEquals("cached result must not re-query", 1, server.requestCount)
    }

    @Test
    fun failureIsNotCached() = runTest {
        enableEnrichment()
        server.enqueue(MockResponse().setResponseCode(404))
        val result = repository.lookup(book())
        assertNull(result)
        assertNull(database.enrichmentDao().get("LIBRIVOX:secret-id-123"))
    }

    @Test
    fun queryCarriesOnlyBibliographicData() = runTest {
        enableEnrichment()
        server.enqueue(MockResponse().setBody(exactResponse).setHeader("Content-Type", "application/json"))
        repository.lookup(book(id = "secret-id-123"))
        val request = server.takeRequest(5, java.util.concurrent.TimeUnit.SECONDS)
        assertTrue(request != null)
        val path = request!!.path.orEmpty()
        requestPaths.add(path)
        assertTrue(path.contains("title=Metamorphosis"))
        assertTrue(path.contains("author=Franz"))
        // Private identifiers never leave the device with the query.
        assertFalse(path.contains("secret-id-123"))
        assertFalse(path.contains("LIBRIVOX"))
    }

    // --- M51: empty-lookup caching, the record TTL, the placeholder author ---

    private fun repo(ttlMillis: Long) = EnrichmentRepositoryImpl(
        Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(OkHttpClient.Builder().build())
            .addConverterFactory(
                Json { ignoreUnknownKeys = true }
                    .asConverterFactory("application/json".toMediaType()),
            )
            .build()
            .create(OpenLibraryApi::class.java),
        database.enrichmentDao(),
        FakeHolder.settingsRepository,
        ttlMillis,
    )

    @Test
    fun anEmptyLookupIsCachedAndDoesNotReQuery() = runTest {
        val shortTtl = repo(ttlMillis = Long.MAX_VALUE)
        server.enqueue(
            MockResponse().setBody("""{"numFound":0,"docs":[]}""")
                .setHeader("Content-Type", "application/json"),
        )
        enableEnrichment()
        assertNull("an empty lookup reads as no record", shortTtl.lookup(book()))
        assertEquals(1, server.requestCount)
        // The NONE record ends the next lookup without a request (M51).
        assertNull(shortTtl.lookup(book()))
        assertEquals("the cached empty lookup", 1, server.requestCount)
        val stored = database.enrichmentDao().get("LIBRIVOX:secret-id-123")
        assertEquals("NONE", stored?.confidence)
    }

    @Test
    fun anExpiredRecordIsReLookedUp() = runTest {
        // Negative TTL: every stored record is already stale - guaranteed
        // re-lookup (a 0 TTL could race a same-millisecond hit).
        val zeroTtl = repo(ttlMillis = -1000)
        enableEnrichment()
        server.enqueue(MockResponse().setBody(exactResponse).setHeader("Content-Type", "application/json"))
        server.enqueue(MockResponse().setBody(exactResponse).setHeader("Content-Type", "application/json"))
        val first = zeroTtl.lookup(book())
        assertEquals("OL40762735W", first?.workKey)
        val second = zeroTtl.lookup(book())
        assertEquals("re-looked-up after the TTL", "OL40762735W", second?.workKey)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun thePlaceholderAuthorUnknownIsNeverQueried() = runTest {
        enableEnrichment()
        server.enqueue(MockResponse().setBody(exactResponse).setHeader("Content-Type", "application/json"))
        val iaBook = Book(
            id = "ia-unknown",
            source = BookSource.INTERNET_ARCHIVE,
            title = "Metamorphosis",
            author = "Unknown", // IA's placeholder
        )
        repository.lookup(iaBook)
        val request = server.takeRequest(5, java.util.concurrent.TimeUnit.SECONDS)
        assertTrue(request != null)
        val path = request!!.path.orEmpty()
        assertTrue(path.contains("title=Metamorphosis"))
        assertFalse("the placeholder never becomes an author query", path.contains("author="))
    }

    @Test
    fun aTitleOnlyMatchStaysUnlinked() = runTest {
        // Review round 2, item 10: with no real author in the query, a title
        // match is weak evidence - AMBIGUOUS, never EXACT (nothing links on
        // it, so nothing dedupes on a guess).
        val titleOnly = repo(ttlMillis = Long.MAX_VALUE)
        server.enqueue(MockResponse().setBody(exactResponse).setHeader("Content-Type", "application/json"))
        enableEnrichment()
        val record = titleOnly.lookup(book(author = "Unknown"))
        assertEquals(EnrichmentConfidence.AMBIGUOUS, record?.confidence)
        assertNull("a title-only match never links", record?.workKey)
    }
}