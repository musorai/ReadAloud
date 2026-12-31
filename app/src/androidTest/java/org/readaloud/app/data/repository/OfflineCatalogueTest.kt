// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.data.local.db.ReadAloudDatabase
import org.readaloud.app.data.remote.NetworkMonitor
import org.readaloud.app.domain.model.AccessKind
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoveryAccess
import org.readaloud.app.domain.model.DiscoveryQuery
import org.readaloud.app.domain.model.DiscoverySourceMode
import org.readaloud.app.testing.FakeBookRepository
import org.readaloud.app.testing.FakeEntitySearchRepository
import org.readaloud.app.testing.FakePlaybackRepository
import org.readaloud.app.testing.FakeSettingsRepository

@RunWith(AndroidJUnit4::class)
class OfflineCatalogueTest {
    @Test
    fun savedMetadataAnswersDifferentQueriesOfflineWithoutUsingDisabledSourcesOrAnotherAccount() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, ReadAloudDatabase::class.java).build()
        try {
            val saved = OfflineCatalogue(database)
            val settings = FakeSettingsRepository()
            val provider = FakeBookRepository()
            val online = MutableStateFlow(true)
            val network = object : NetworkMonitor {
                override val isOnline = online
                override val isOnWifiFlow = flowOf(true)
                override fun isCurrentlyOnline() = online.value
                override fun isOnWifi() = true
            }
            val catalogue = UnifiedDiscoveryRepository(
                provider, FakeEntitySearchRepository(), settings, network, FakePlaybackRepository(), saved,
            )
            val first = Book(
                "public-recording", BookSource.LIBRIVOX, "Северное сияние", "Мира Вейл",
                language = "ru", coverUrl = "https://example.test/cover", rating = 4.7,
            )
            val privateBook = first.copy(id = "personal", source = BookSource.ABS_SERVER, title = "Вторая книга")
            val origin = settings.state.value.copy(
                enabledSources = listOf(BookSource.LIBRIVOX.name, BookSource.ABS_SERVER.name),
                absUsername = "listener-one", absUrl = "https://example.test/", absLibraryId = "fiction",
            )
            settings.state.value = origin
            provider.perSourceSearch = mapOf(BookSource.LIBRIVOX to listOf(first), BookSource.ABS_SERVER to listOf(privateBook))
            assertEquals(2, catalogue.search(DiscoveryQuery("first online query", includeEntities = false)).books.size)
            val before = provider.searchQueries.size
            online.value = false
            val offline = catalogue.search(DiscoveryQuery("МИРА сияние", languages = listOf("ru"), includeEntities = false))
            assertTrue(offline.cached && offline.fromCache)
            val row = offline.books.single()
            assertEquals(first.id, row.id)
            assertNull(row.coverUrl)
            assertNull(row.rating)
            assertEquals(AccessKind.UNKNOWN, DiscoveryAccess.classify(row, DiscoveryAccess.Inputs()).kind)
            assertEquals(before, provider.searchQueries.size)
            assertEquals("personal", catalogue.search(DiscoveryQuery("Вторая", includeEntities = false)).books.single().id)
            settings.state.value = origin.copy(absUsername = "listener-two")
            assertTrue(catalogue.search(DiscoveryQuery("Вторая", includeEntities = false)).books.isEmpty())
            settings.state.value = origin.copy(
                enabledSources = emptyList(), discoverySourceMode = DiscoverySourceMode.EXPLICIT,
            )
            assertTrue(catalogue.search(DiscoveryQuery("сияние", includeEntities = false)).books.isEmpty())
            assertEquals(before, provider.searchQueries.size)
        } finally {
            database.close()
        }
    }

    @Test
    fun canonicalOfflineBrowseMatchesRussianLabelAndPrefersCanonicalTokens() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, ReadAloudDatabase::class.java).build()
        try {
            val index = OfflineCatalogue(database)
            val settings = FakeSettingsRepository()
            settings.state.value = settings.state.value.copy(
                enabledSources = listOf(BookSource.AKNINGA.name),
                discoverySourceMode = DiscoverySourceMode.EXPLICIT,
            )
            val current = settings.state.value
            val partition = index.partition(BookSource.AKNINGA, current)!!
            index.record(
                BookSource.AKNINGA,
                partition,
                listOf(
                    Book(
                        id = "ak-scifi", source = BookSource.AKNINGA, title = "Фантастика тест", author = "Автор",
                        genre = "Фантастика, фэнтези", genres = listOf("Фантастика, фэнтези"), language = "ru",
                    ),
                ),
            )
            val mixedQuery = DiscoveryQuery(
                canonicalGenreIds = listOf("fantasy_scifi"), genres = listOf("wrong-legacy-token"), languagesAll = true,
            )
            assertEquals(
                listOf("ak-scifi"),
                index.read(BookSource.AKNINGA, partition, mixedQuery, current, 0).books.map { it.id },
            )
            assertTrue(
                index.read(
                    BookSource.AKNINGA, partition,
                    DiscoveryQuery(canonicalGenreIds = listOf("romance"), languagesAll = true), current, 0,
                ).books.isEmpty(),
            )
        } finally {
            database.close()
        }
    }
}
