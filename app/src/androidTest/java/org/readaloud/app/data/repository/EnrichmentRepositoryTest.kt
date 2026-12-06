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
        repository = EnrichmentRepositoryImpl(api, database.enrichmentDao(), FakeHolder.settingsRepository)
    }

    @After
    fun teardown() = server.shutdown()

    private fun book(id: String = "secret-id-123") = Book(
        id = id,
        source = BookSource.LIBRIVOX,
        title = "Metamorphosis",
        author = "Franz Kafka",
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
}