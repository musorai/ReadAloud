// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.service

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SleepRewindUndoTest {
    @get:Rule
    val temp = TemporaryFolder()

    private var nowMs = 1_000_000L

    private suspend fun <T> withRestartableStore(
        file: File,
        block: suspend (SleepRewindUndoStore) -> T,
    ): T {
        val job = Job()
        val dataStore = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(Dispatchers.IO + job),
            produceFile = { file },
        )
        return try {
            block(SleepRewindUndoStore(dataStore, nowMs = { nowMs }))
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun persistedUndoIsConsumedOnceWithinFiveMinutes() = runBlocking {
        val file = temp.root.resolve("undo.preferences_pb")
        withRestartableStore(file) { store ->
            store.recordSleepRewind(
                rewoundFromMs = 125_000L,
                rewoundToMs = 95_000L,
                bookId = "book-1",
                instanceId = "server-1",
            )
        }

        nowMs += 5_000L
        withRestartableStore(file) { restarted ->
            assertEquals(
                95_000L,
                restarted.peekSleepRewindUndo("book-1", "server-1")?.rewoundToMs,
            )
            val consumed = restarted.takeSleepRewindUndo(
                bookId = "book-1",
                instanceId = "server-1",
                currentPositionMs = 96_500L,
            )
            assertEquals(125_000L, consumed?.rewoundFromMs)
            assertTrue(consumed?.consumed == true)
        }

        withRestartableStore(file) { restarted ->
            assertNull(
                restarted.takeSleepRewindUndo("book-1", "server-1", 95_000L),
            )
        }
    }

    @Test
    fun wrongItemExpiredOrMovedBeyondTwoSecondsCannotConsume() = runBlocking {
        val file = temp.root.resolve("eligibility.preferences_pb")
        withRestartableStore(file) { store ->
            store.recordSleepRewind(125_000L, 95_000L, "book-1", "server-1")

            assertNull(store.takeSleepRewindUndo("book-2", "server-1", 95_000L))
            assertNull(store.takeSleepRewindUndo("book-1", "server-2", 95_000L))
            assertNull(store.takeSleepRewindUndo("book-1", "server-1", 97_001L))
            val atToleranceBoundary = store.takeSleepRewindUndo("book-1", "server-1", 97_000L)
            assertEquals(125_000L, atToleranceBoundary?.rewoundFromMs)

            store.recordSleepRewind(125_000L, 95_000L, "book-1", "server-1")
            nowMs += 300_001L
            assertNull(store.takeSleepRewindUndo("book-1", "server-1", 95_000L))
        }
    }
}
