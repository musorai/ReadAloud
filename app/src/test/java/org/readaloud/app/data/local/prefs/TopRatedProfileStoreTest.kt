// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.prefs

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.readaloud.app.domain.model.*
import org.readaloud.app.testing.InMemoryPreferencesDataStore

class TopRatedProfileStoreTest {
    @Test fun addsTopRatedOnceWithoutOverwritingCustomPinsAndHonoursEditsAndDeletion() = runBlocking {
        val data = InMemoryPreferencesDataStore()
        val store = DiscoveryProfileStore(data)
        val id = "default-top_rated"
        assertTrue(id in store.profiles.first().pinnedIds)
        data.edit {
            it[stringPreferencesKey("discovery_profiles")] =
                """{"profiles":[{"id":"mine","name":"Mine"}],"activeId":"mine","pinnedIds":["mine"]}"""
        }
        val saved = store.profiles.first()
        assertEquals(listOf("mine"), saved.pinnedIds)
        assertEquals("mine", saved.activeId)
        val top = saved.profiles.single { it.kind == ProfileKind.TOP_RATED }
        assertEquals(ExternalProviderId.entries.toSet(), top.ratingProviders)
        val edited = top.copy(ratingProviders = setOf(ExternalProviderId.GOODREADS), includeCatalogueRatings = false)
        store.editProfiles { it.edited(edited, pin = true) }
        assertEquals(edited, DiscoveryProfileStore(data).profiles.first().profiles.single { it.id == id })
        store.editProfiles { it.removed(id) }
        assertEquals("mine", DiscoveryProfileStore(data).profiles.first().profiles.single().id)
    }
}
