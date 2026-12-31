// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.portability

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.data.imports.LibraryCsv
import org.readaloud.app.data.imports.LibraryImportRepository
import org.readaloud.app.data.local.db.ReadAloudDatabase
import org.readaloud.app.data.local.prefs.DiscoveryProfileStore
import org.readaloud.app.data.local.prefs.PortablePreferences
import org.readaloud.app.domain.model.DiscoveryProfile
import org.readaloud.app.domain.model.DiscoveryProfiles

@RunWith(AndroidJUnit4::class)
class PortableDiscoveryRepositoryTest {
    @Test
    fun backupRestoresLibraryAndPinsOnAnIndependentStoreAndAppliesADeletionOnce() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val work = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val directory = checkNotNull(File(context.cacheDir, "portable-${System.nanoTime()}").apply { mkdir() })
        val first = Room.inMemoryDatabaseBuilder(context, ReadAloudDatabase::class.java).build()
        val second = Room.inMemoryDatabaseBuilder(context, ReadAloudDatabase::class.java).build()
        try {
            val prefsA = PreferenceDataStoreFactory.create(scope = work, produceFile = { File(directory, "a.preferences_pb") })
            val prefsB = PreferenceDataStoreFactory.create(scope = work, produceFile = { File(directory, "b.preferences_pb") })
            val profileA = DiscoveryProfileStore(prefsA)
            val profileB = DiscoveryProfileStore(prefsB)
            val portabilityA = PortableDiscoveryRepository(first, PortablePreferences(prefsA))
            val portabilityB = PortableDiscoveryRepository(second, PortablePreferences(prefsB))
            val importA = LibraryImportRepository(first)
            val importB = LibraryImportRepository(second)
            val file = LibraryCsv.parse(LibraryCsv.TEMPLATE.byteInputStream())
            importA.commit(file, file.defaultMapping, importA.preview(file, file.defaultMapping))
            val libraryKey = importA.holdings.first().single().key
            importA.setRating(libraryKey, 4)
            val profile = DiscoveryProfile("custom-profile", "Own favourites")
            profileA.editProfiles { DiscoveryProfiles().edited(profile, pin = true) }

            val password = "separate device fixture".toCharArray()
            val source = PortableSnapshot().update(portabilityA.values())
            val encrypted = DiscoveryBackup.encrypt(source, password)
            val decoded = DiscoveryBackup.decrypt(encrypted, password)
            val local = portabilityB.values()
            val plan = portabilityB.previewImport(local, decoded)
            val choices = plan.conflicts.associate { it.key to true }
            portabilityB.apply(local, plan.resolved(choices))
            val restored = importB.holdings.first().single()
            assertEquals(libraryKey, restored.key)
            assertEquals(4f, restored.rating)
            assertEquals(listOf(profile.id), profileB.profiles.first().pinnedIds)
            assertNull(second.portableRestoreDao().pending())

            val before = portabilityB.values()
            val holdingRecord = before.keys.single { it.startsWith("holding|") }
            val after = decoded.update(before - holdingRecord)
            portabilityB.apply(before, after)
            assertTrue(importB.holdings.first().isEmpty())
            portabilityB.apply(portabilityB.values(), after)
            assertTrue(importB.holdings.first().isEmpty())
        } finally {
            first.close()
            second.close()
            work.cancel()
            directory.deleteRecursively()
        }
    }
}
