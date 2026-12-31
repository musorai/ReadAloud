// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.testing

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.data.local.db.ReadAloudDatabase
import org.readaloud.app.data.local.db.dao.BookDao
import org.readaloud.app.data.local.db.dao.PlaybackPositionDao
import org.readaloud.app.data.local.db.entity.BookEntity
import org.readaloud.app.data.local.db.entity.PlaybackPositionEntity
import org.readaloud.app.di.UpdatesDataStore

/**
 * [FakePersistenceModule] proof (review remediation plan F0.3, finding T5):
 * the test graph runs on ONE in-memory database and ONE in-memory updates
 * store, both pinned on [FakeHolder], and [FakeHolder.reset] empties them.
 * Nothing a test writes reaches a file.
 *
 * Each test method gets its own Hilt component, so the identity assertions
 * below also show that every component is handed the same pinned instance.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
class FakePersistenceModuleTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @Inject
    lateinit var database: ReadAloudDatabase

    @Inject
    lateinit var bookDao: BookDao

    @Inject
    lateinit var playbackPositionDao: PlaybackPositionDao

    @Inject
    @UpdatesDataStore
    lateinit var updatesDataStore: DataStore<Preferences>

    @Before
    fun setUp() {
        hiltRule.inject()
        FakeHolder.reset()
    }

    private fun book(id: String) = BookEntity(
        id = id,
        source = "LIBRIVOX",
        title = "Book $id",
        author = "Author",
        genre = null,
        description = null,
        coverUrl = null,
        durationMs = null,
    )

    private fun position(bookId: String) = PlaybackPositionEntity(
        bookId = bookId,
        bookSource = "LIBRIVOX",
        chapterId = "$bookId-ch1",
        positionMs = 1_000L,
        updatedAt = 1L,
    )

    @Test
    fun theDatabaseIsInMemory() {
        // Room names an in-memory database ":memory:"; the production database
        // would answer with its file under the app's databases directory.
        assertEquals(":memory:", database.openHelper.readableDatabase.path)
    }

    @Test
    fun everyComponentIsHandedTheDatabasePinnedOnFakeHolder() {
        assertSame(FakeHolder.database, database)
        assertSame(FakeHolder.database.bookDao(), bookDao)
        assertSame(FakeHolder.database.playbackPositionDao(), playbackPositionDao)
    }

    @Test
    fun anInjectedDaoAndThePinnedDatabaseAreTheSameTables() = runBlocking {
        bookDao.insertOrIgnore(book("book1"))

        assertEquals("book1", FakeHolder.database.bookDao().getById("book1", "LIBRIVOX")?.id)
    }

    @Test
    fun resetEmptiesTheTables() = runBlocking {
        bookDao.insertOrIgnore(book("book1"))
        playbackPositionDao.upsert(position("book1"))
        assertNotNull(bookDao.getById("book1", "LIBRIVOX"))
        assertNotNull(playbackPositionDao.get("book1", "LIBRIVOX"))

        FakeHolder.reset()

        assertNull(bookDao.getById("book1", "LIBRIVOX"))
        assertNull(playbackPositionDao.get("book1", "LIBRIVOX"))
    }

    @Test
    fun theUpdatesStoreIsTheOnePinnedOnFakeHolder() {
        assertSame(FakeHolder.updatesDataStore, updatesDataStore)
    }

    @Test
    fun resetEmptiesTheUpdatesStore() = runBlocking {
        updatesDataStore.updateData { preferences ->
            preferences.toMutablePreferences().apply {
                set(SCAN_BASELINE, 42L)
            }
        }
        assertEquals(42L, updatesDataStore.data.first()[SCAN_BASELINE])

        FakeHolder.reset()

        assertNull(updatesDataStore.data.first()[SCAN_BASELINE])
    }

    private companion object {
        /** The preference the updates scan stores its baseline under. */
        val SCAN_BASELINE = longPreferencesKey("baseline_scan_at")
    }
}
