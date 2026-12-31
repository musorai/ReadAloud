// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.db

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.data.local.db.entity.SearchCacheEntity

@RunWith(AndroidJUnit4::class)
class SearchCacheDaoTest {

    private lateinit var database: ReadAloudDatabase

    @Before
    fun setup() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            ReadAloudDatabase::class.java,
        ).allowMainThreadQueries().build()
    }

    @After
    fun teardown() {
        database.close()
    }

    private fun entry(key: String = "LIBRIVOX:sherlock:0", cachedAt: Long = System.currentTimeMillis()) =
        SearchCacheEntity(
            key = key,
            source = "LIBRIVOX",
            query = "sherlock",
            resultsJson = """[{"id":"1"}]""",
            cachedAt = cachedAt,
        )

    @Test
    fun freshEntryIsReturned() = runTest {
        val dao = database.searchCacheDao()
        val now = System.currentTimeMillis()
        dao.upsert(entry(cachedAt = now))
        val loaded = dao.getFresh(key = "LIBRIVOX:sherlock:0", minCachedAt = now - 3_600_000)
        assertEquals("sherlock", loaded?.query)
    }

    @Test
    fun expiredEntryIsNotReturnedByGetFresh() = runTest {
        val dao = database.searchCacheDao()
        dao.upsert(entry(cachedAt = 1_000L))
        assertNull(dao.getFresh(key = "LIBRIVOX:sherlock:0", minCachedAt = System.currentTimeMillis()))
        // ...but the offline fallback can still read it
        assertEquals("sherlock", dao.getAny(key = "LIBRIVOX:sherlock:0")?.query)
    }

    @Test
    fun deleteExpiredRemovesOldEntriesOnly() = runTest {
        val dao = database.searchCacheDao()
        dao.upsert(entry(key = "old", cachedAt = 1_000L))
        dao.upsert(entry(key = "new", cachedAt = System.currentTimeMillis()))
        dao.deleteExpired(maxAge = System.currentTimeMillis() - 60_000)
        assertNull(dao.getAny("old"))
        // The "new" key survives; its query is the helper default "sherlock"
        assertEquals("sherlock", dao.getAny("new")?.query)
    }
}