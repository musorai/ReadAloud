// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.db

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.data.local.db.entity.ServerCopyEntity

/**
 * Marker-edge case 4 (the marker-edge-cases round): the REAL Room
 * [org.readaloud.app.data.local.db.dao.ServerCopyDao] marker guards, against
 * an in-memory database (no fakes): [org.readaloud.app.data.local.db.dao.ServerCopyDao.markCopyingUnlessSent]
 * and [org.readaloud.app.data.local.db.dao.ServerCopyDao.deleteUnlessMarked]
 * must keep an UPLOAD_SENT or FAILED_PENDING_SCAN row untouched - the SQL
 * predicates are what protects the upload marker from every caller.
 */
@RunWith(AndroidJUnit4::class)
class ServerCopyDaoTest {

    private lateinit var database: ReadAloudDatabase

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            ReadAloudDatabase::class.java,
        ).build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun entity(status: String, bookKey: String = "LIBRIVOX:b1") = ServerCopyEntity(
        bookKey = bookKey,
        itemId = null,
        status = status,
        bookId = "b1",
        source = "LIBRIVOX",
        title = "Book",
        author = "Author",
    )

    @Test
    fun markCopyingUnlessSentInsertsAnAbsentRowAsCopying() = runBlocking {
        val created = database.serverCopyDao().markCopyingUnlessSent(entity("COPYING"))
        assertTrue("an absent row is created as COPYING", created)
        val row = database.serverCopyDao().get("LIBRIVOX:b1")!!
        assertEquals("COPYING", row.status)
        assertEquals("b1", row.bookId)
        assertEquals("LIBRIVOX", row.source)
    }

    @Test
    fun markCopyingUnlessSentKeepsAMarkerRow() = runBlocking {
        database.serverCopyDao().upsert(entity("UPLOAD_SENT"))
        assertFalse(
            "an UPLOAD_SENT row is protected",
            database.serverCopyDao().markCopyingUnlessSent(entity("COPYING")),
        )
        assertEquals("UPLOAD_SENT", database.serverCopyDao().get("LIBRIVOX:b1")!!.status)

        database.serverCopyDao().upsert(entity("FAILED_PENDING_SCAN"))
        assertFalse(
            "a FAILED_PENDING_SCAN row is protected",
            database.serverCopyDao().markCopyingUnlessSent(entity("COPYING")),
        )
        assertEquals("FAILED_PENDING_SCAN", database.serverCopyDao().get("LIBRIVOX:b1")!!.status)
    }

    @Test
    fun markCopyingUnlessSentMarksAFailedRowCopying() = runBlocking {
        database.serverCopyDao().upsert(entity("FAILED"))
        assertTrue(
            "a FAILED row may start a fresh copy",
            database.serverCopyDao().markCopyingUnlessSent(entity("COPYING")),
        )
        assertEquals("COPYING", database.serverCopyDao().get("LIBRIVOX:b1")!!.status)
    }

    @Test
    fun deleteUnlessMarkedDeletesANonMarkerRow() = runBlocking {
        database.serverCopyDao().upsert(entity("COPYING"))
        assertTrue(database.serverCopyDao().deleteUnlessMarked("LIBRIVOX:b1") > 0)
        assertEquals(null, database.serverCopyDao().get("LIBRIVOX:b1"))
    }

    @Test
    fun deleteUnlessMarkedKeepsAMarkerRow() = runBlocking {
        database.serverCopyDao().upsert(entity("UPLOAD_SENT"))
        assertFalse(
            "an UPLOAD_SENT row survives the conditional delete",
            database.serverCopyDao().deleteUnlessMarked("LIBRIVOX:b1") > 0,
        )
        assertEquals("UPLOAD_SENT", database.serverCopyDao().get("LIBRIVOX:b1")!!.status)

        database.serverCopyDao().upsert(entity("FAILED_PENDING_SCAN"))
        assertFalse(
            "a FAILED_PENDING_SCAN row survives the conditional delete",
            database.serverCopyDao().deleteUnlessMarked("LIBRIVOX:b1") > 0,
        )
        assertEquals("FAILED_PENDING_SCAN", database.serverCopyDao().get("LIBRIVOX:b1")!!.status)
    }

    @Test
    fun upsertFailureUnlessMarkedPreservesMarkersAndAllRowFields() = runBlocking {
        val uploadSent = entity("UPLOAD_SENT", bookKey = "LIBRIVOX:up").copy(
            itemId = "item-up",
            copiedAt = 1_700_000_000_111L,
            title = "Uploaded Title",
            author = "Uploaded Author",
            bookId = "b-up",
        )
        val pendingScan = entity("FAILED_PENDING_SCAN", bookKey = "LIBRIVOX:scan").copy(
            itemId = "item-scan",
            copiedAt = 1_700_000_000_222L,
            title = "Pending Title",
            author = "Pending Author",
            bookId = "b-scan",
        )
        database.serverCopyDao().upsert(uploadSent)
        database.serverCopyDao().upsert(pendingScan)

        // A failure arriving after the upload was sent (e.g. the destination
        // server-mismatch guard or a post-upload failure path) must touch
        // NEITHER the marker status NOR any other column.
        database.serverCopyDao().upsertFailureUnlessMarked(
            entity("FAILED", bookKey = "LIBRIVOX:up").copy(title = "Clobbered Title"),
        )
        database.serverCopyDao().upsertFailureUnlessMarked(
            entity("FAILED", bookKey = "LIBRIVOX:scan").copy(title = "Clobbered Title"),
        )

        val upRow = database.serverCopyDao().get("LIBRIVOX:up")!!
        assertEquals("UPLOAD_SENT", upRow.status)
        assertEquals(uploadSent, upRow)
        val scanRow = database.serverCopyDao().get("LIBRIVOX:scan")!!
        assertEquals("FAILED_PENDING_SCAN", scanRow.status)
        assertEquals(pendingScan, scanRow)
    }

    @Test
    fun upsertFailureUnlessMarkedUpdatesStatusOnlyOnUnmarkedRowsAndInsertsWhenAbsent() = runBlocking {
        val copying = entity("COPYING", bookKey = "LIBRIVOX:copying").copy(
            itemId = "kept-item",
            copiedAt = 1_700_000_000_333L,
            title = "Kept Title",
            author = "Kept Author",
            bookId = "kept-book",
            source = "LIBRIVOX",
        )
        database.serverCopyDao().upsert(copying)

        database.serverCopyDao().upsertFailureUnlessMarked(
            entity("FAILED", bookKey = "LIBRIVOX:copying").copy(
                itemId = "ignored-item",
                copiedAt = 999L,
                title = "Failure Title",
                author = "Failure Author",
                bookId = "failure-book",
            ),
        )
        val updated = database.serverCopyDao().get("LIBRIVOX:copying")!!
        assertEquals("FAILED", updated.status)
        assertEquals("only status changes on an existing unmarked row", copying.copy(status = "FAILED"), updated)

        val inserted = entity("FAILED", bookKey = "LIBRIVOX:absent").copy(
            itemId = "inserted-item",
            copiedAt = 1_700_000_000_444L,
            title = "Inserted Title",
            author = "Inserted Author",
            bookId = "inserted-book",
        )
        database.serverCopyDao().upsertFailureUnlessMarked(inserted)
        assertEquals(inserted, database.serverCopyDao().get("LIBRIVOX:absent"))
    }
}
