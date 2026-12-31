// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.data.local.db.ReadAloudDatabase
import org.readaloud.app.data.local.db.entity.SavedSearchEntity
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.EntityType
import org.readaloud.app.domain.model.SavedSearchQuery

/**
 * Phase 12: RoomSavedSearchRepository against in-memory Room - save/rerun/edit/
 * delete/pin plus the corrupted-query tolerance the repository promises.
 */
@RunWith(AndroidJUnit4::class)
class SavedSearchRepositoryTest {

    private lateinit var database: ReadAloudDatabase
    private lateinit var repository: RoomSavedSearchRepository

    @Before
    fun setup() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            ReadAloudDatabase::class.java,
        ).allowMainThreadQueries().build()
        repository = RoomSavedSearchRepository(database.savedSearchDao(), Json { ignoreUnknownKeys = true })
    }

    @After
    fun teardown() {
        database.close()
    }

    private fun query(text: String = "german fairy tales") = SavedSearchQuery(
        text = text,
        entityType = EntityType.BOOKS,
        source = BookSource.LIBRIVOX,
        language = "de",
        genres = listOf("Fairy Tale"),
    )

    @Test
    fun saveThenObserveRoundTripsTheQuery() = runTest {
        val saved = repository.save("German tales", query())
        val observed = repository.observeSavedSearches().first { it.isNotEmpty() }
        assertEquals(1, observed.size)
        assertEquals(saved.id, observed[0].id)
        assertEquals("German tales", observed[0].name)
        assertEquals("de", observed[0].query.language)
        assertEquals(BookSource.LIBRIVOX, observed[0].query.source)
        assertEquals(listOf("Fairy Tale"), observed[0].query.genres)
    }

    @Test
    fun updateRerunsTheEditedQuery() = runTest {
        val saved = repository.save("Original", query("old text"))
        repository.update(saved.copy(query = query("new text")))
        val reloaded = repository.get(saved.id)
        assertEquals("new text", reloaded?.query?.text)
    }

    @Test
    fun deleteRemovesTheSavedSearch() = runTest {
        val saved = repository.save("Temp", query())
        repository.delete(saved.id)
        val observed = repository.observeSavedSearches().first { it.isEmpty() }
        assertTrue(observed.isEmpty())
        assertNull(repository.get(saved.id))
    }

    @Test
    fun setPinnedControlsThePinnedShelfSource() = runTest {
        val first = repository.save("Pinned", query())
        repository.save("Unpinned", query("other"))
        repository.setPinned(first.id, pinned = true)
        val pinned = repository.observePinned().first { it.size == 1 }
        assertEquals(first.id, pinned[0].id)
        assertTrue(pinned[0].pinnedToHome)
    }

    @Test
    fun discoveryFacetsSurviveTheRoundTrip() = runTest {
        // Design 8: the saved search stores the effective query semantics.
        val facets = SavedSearchQuery(
            text = "tales",
            entityType = EntityType.BOOKS,
            genres = listOf("Drama"),
            narrationType = org.readaloud.app.domain.model.NarrationType.HUMAN,
            discoveryMode = org.readaloud.app.domain.model.DiscoveryMode.AVAILABLE,
            durationFacet = org.readaloud.app.domain.model.DurationFacet.MEDIUM,
            listeningFacet = org.readaloud.app.domain.model.ListeningFacet.IN_PROGRESS,
            languages = listOf("de", "en"),
            languagesAll = false,
            discoverySort = "TITLE",
        )
        repository.save("Faceted", facets)
        val observed = repository.observeSavedSearches().first { it.isNotEmpty() }
        val q = observed[0].query
        assertEquals(org.readaloud.app.domain.model.DurationFacet.MEDIUM, q.durationFacet)
        assertEquals(org.readaloud.app.domain.model.ListeningFacet.IN_PROGRESS, q.listeningFacet)
        assertEquals(org.readaloud.app.domain.model.NarrationType.HUMAN, q.narrationType)
        assertEquals(listOf("de", "en"), q.languages)
        assertEquals("TITLE", q.discoverySort)
        // Design 8: the mode persists with the rest of the semantics.
        assertEquals(
            org.readaloud.app.domain.model.DiscoveryMode.AVAILABLE, q.discoveryMode,
        )
    }

    @Test
    fun legacyQueryJsonDecodesToAvailableDefaults() = runTest {
        // Design 8: pre-existing saved searches decode leniently - the new
        // fields fall back to their defaults (available-only, no facets).
        val legacyJson = """
            {"text":"old","entityType":"BOOKS","source":"LIBRIVOX","language":"de",
             "genres":["Fairy Tale"],"narrationType":null,"sort":"TITLE"}
        """.trim()
        database.savedSearchDao().upsert(
            SavedSearchEntity(
                id = "legacy",
                name = "Legacy",
                queryJson = legacyJson,
                pinnedToHome = false,
                createdAt = 1L,
            ),
        )
        val loaded = repository.get("legacy")
        assertTrue(loaded != null)
        val q = loaded!!.query
        assertEquals("old", q.text)
        assertEquals(
            org.readaloud.app.domain.model.DiscoveryMode.AVAILABLE, q.discoveryMode,
        )
        assertEquals(
            org.readaloud.app.domain.model.DurationFacet.ANY, q.durationFacet,
        )
        assertEquals(
            org.readaloud.app.domain.model.ListeningFacet.ANY, q.listeningFacet,
        )
        assertTrue(q.languages.isEmpty())
        assertEquals(false, q.languagesAll)
        assertNull(q.discoverySort)
    }

    @Test
    fun corruptedQueryJsonIsSkippedNotCrashing() = runTest {
        database.savedSearchDao().upsert(
            SavedSearchEntity(
                id = "broken",
                name = "Broken",
                queryJson = "{not valid json",
                pinnedToHome = false,
                createdAt = 1L,
            ),
        )
        // The flow emits (empty) rather than throwing; the row simply disappears.
        val observed = repository.observeSavedSearches().first { it.isEmpty() }
        assertTrue(observed.isEmpty())
        assertNull(repository.get("broken"))
    }
}