// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.imports

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.data.local.db.ReadAloudDatabase
import org.readaloud.app.data.local.db.entity.LibraryScanPolicy
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoverySourceMode
import org.readaloud.app.domain.model.SearchQuery
import org.readaloud.app.domain.model.SourcePage
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.testing.FakeBookRepository
import org.readaloud.app.testing.FakeSettingsRepository

@RunWith(AndroidJUnit4::class)
class LibraryAudioRepositoryTest {
    @Test
    fun onlyApprovedRecipientReceivesTitleAndLateResultsCannotSurvivePolicyChange() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, ReadAloudDatabase::class.java).build()
        try {
            val collection = LibraryImportRepository(database)
            val file = LibraryCsv.parse("title,author,id\nPrivate marker,A Person,one".byteInputStream())
            collection.commit(file, file.defaultMapping, collection.preview(file, file.defaultMapping))
            val key = collection.holdings.first().single().key.routeId
            val settings = FakeSettingsRepository()
            val started = CompletableDeferred<Unit>()
            val delayed = CompletableDeferred<SourcePage>()
            val requests = mutableListOf<SearchQuery>()
            val provider = object : BookRepository by FakeBookRepository() {
                override suspend fun search(query: SearchQuery): SourcePage {
                    requests += query
                    started.complete(Unit)
                    return delayed.await()
                }
            }
            val audio = LibraryAudioRepository(context, database, collection, provider, settings)
            val dao = database.libraryAudioDao()
            assertTrue(audio.runScan("consent-missing"))
            assertTrue(requests.isEmpty())

            val eligibility = audio.scanInfo.first().eligible.joinToString(",", transform = BookSource::name)
            dao.savePolicy(LibraryScanPolicy(
                generation = "first-consent", state = LibraryConsentState.ACTIVE.name,
                recipients = BookSource.LIBRIVOX.name, eligibility = eligibility, wifiOnly = false,
            ))
            val running = async { audio.runScan("first-consent") }
            started.await()
            assertEquals(BookSource.LIBRIVOX, requests.single().source)
            assertEquals("Private marker", requests.single().query)
            assertFalse(requests.single().useQueryCache)
            settings.state.value = settings.state.value.copy(
                enabledSources = emptyList(), discoverySourceMode = DiscoverySourceMode.EXPLICIT,
            )
            delayed.complete(SourcePage(listOf(Book("recording", BookSource.LIBRIVOX, "Private marker", "A Person"))))
            assertTrue(running.await())
            assertTrue(dao.results().isEmpty())
            assertEquals(LibraryAudioState.UNCHECKED, audio.evidence.first().getValue(key).state)

            settings.state.value = settings.state.value.copy(
                enabledSources = listOf(BookSource.LIBRIVOX.name), discoverySourceMode = DiscoverySourceMode.EXPLICIT,
            )
            dao.savePolicy(LibraryScanPolicy(
                generation = "second-consent", state = LibraryConsentState.ACTIVE.name,
                recipients = BookSource.LIBRIVOX.name, eligibility = BookSource.LIBRIVOX.name, wifiOnly = false,
            ))
            assertTrue(audio.runScan("second-consent"))
            assertEquals(2, requests.size)
            val found = audio.evidence.first().getValue(key)
            assertEquals(LibraryAudioState.FOUND, found.state)
            assertEquals("recording", found.options.single().id)
        } finally {
            database.close()
        }
    }
}
