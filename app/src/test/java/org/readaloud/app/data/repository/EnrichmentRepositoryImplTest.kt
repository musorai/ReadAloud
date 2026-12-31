// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.readaloud.app.data.local.db.dao.EnrichmentDao
import org.readaloud.app.data.local.db.entity.EnrichmentEntity
import org.readaloud.app.data.remote.enrichment.OpenLibraryApi
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.testing.TestSettingsRepository
import retrofit2.Retrofit

/**
 * F3.11 (S5): enrichment of ABS_SERVER books is private scope — it is skipped
 * unless the same confirmation as expanded discovery
 * (`expansionDisclosureAccepted`) was given. Public-source books only need the
 * regular enrichment opt-in.
 */
class EnrichmentRepositoryImplTest {

    /** Hand-rolled in-memory DAO (the project has no Robolectric on the JVM). */
    private class FakeEnrichmentDao : EnrichmentDao {
        val rows = mutableMapOf<String, EnrichmentEntity>()
        override fun observe(bookKey: String): Flow<EnrichmentEntity?> = flow { emit(rows[bookKey]) }
        override suspend fun get(bookKey: String): EnrichmentEntity? = rows[bookKey]
        override suspend fun upsert(record: EnrichmentEntity) {
            rows[record.bookKey] = record
        }
    }

    private lateinit var server: MockWebServer
    private lateinit var settings: TestSettingsRepository
    private lateinit var repository: EnrichmentRepositoryImpl

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        settings = TestSettingsRepository()
        val json = Json { ignoreUnknownKeys = true }
        val api = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(OpenLibraryApi::class.java)
        repository = EnrichmentRepositoryImpl(api, FakeEnrichmentDao(), settings)
    }

    @After
    fun tearDown() = server.shutdown()

    private fun book(source: BookSource) = Book(
        id = "item1",
        source = source,
        title = "A Book Title",
        author = "An Author",
    )

    @Test
    fun serverBooksWithoutDisclosureAreSkippedBeforeAnyRequest() = runTest {
        settings.state.value = settings.state.value.copy(
            enrichmentEnabled = true,
            expansionDisclosureAccepted = false,
        )

        val record = repository.lookup(book(BookSource.ABS_SERVER))

        // Private scope: skipped entirely, no bibliographic query leaves.
        assertNull(record)
        assertEquals("no request was made", 0, server.requestCount)
    }

    @Test
    fun serverBooksWithDisclosureEnrichLikePublicBooks() = runTest {
        settings.state.value = settings.state.value.copy(
            enrichmentEnabled = true,
            expansionDisclosureAccepted = true,
        )
        server.enqueue(
            MockResponse()
                .setBody("""{"docs":[{"key":"/works/OL1","title":"A Book Title"}]}""")
                .setHeader("Content-Type", "application/json"),
        )

        val record = repository.lookup(book(BookSource.ABS_SERVER))

        assertEquals("OL1", record?.workKey)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun publicSourceBooksFollowTheRegularOptIn() = runTest {
        // Opt-in off: nothing leaves for a public-source book either.
        assertNull(repository.lookup(book(BookSource.LIBRIVOX)))
        assertEquals(0, server.requestCount)

        // Opt-in on: the lookup runs without any disclosure flag.
        settings.state.value = settings.state.value.copy(enrichmentEnabled = true)
        server.enqueue(
            MockResponse()
                .setBody("""{"docs":[{"key":"/works/OL2","title":"A Book Title"}]}""")
                .setHeader("Content-Type", "application/json"),
        )
        assertEquals("OL2", repository.lookup(book(BookSource.LIBRIVOX))?.workKey)
        assertEquals(1, server.requestCount)
    }
}
