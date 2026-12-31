// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.prodwire

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.data.local.db.ReadAloudDatabase
import org.readaloud.app.data.local.db.entity.BookEntity

/**
 * D01.3 production-wired foundation, part 2 of 3: file-backed persistence.
 *
 * The writes below go through the PRODUCTION graph the UI uses - the real
 * `BookDao` and `SettingsRepositoryImpl` bound to the app's own on-disk
 * stores (the fresh data dir comes from ProdWiredRunner's isolation wipe) -
 * and every claim here is checked against the FILES, not against an
 * in-memory read-back alone:
 *
 *  - Room: the write goes to a UNIQUE per-run row (a fixed id could hide a
 *    no-op insert on a reused fixture - cacheMetadata is insertOrIgnore, so
 *    a leftover row would keep stale bytes): prior absence is asserted
 *    through an independent file-backed connection, the production write
 *    lands in the `readaloud.db` FILE (read back by that same connection),
 *    and the row is cleaned in a `finally` with the absence proven again.
 *  - DataStore: after the production settings write, the preferences file
 *    exists on disk, its raw bytes carry the written key, and the ACTUAL
 *    stored bytes decode - through an independent DataStore instance on a
 *    copy of the file, with the real codec - to the written value. The
 *    written value always differs from the fixture's starting value, so the
 *    case cannot pass as a no-op on a reused fixture.
 *
 * Scope honesty: this proves durable on-disk persistence of the running
 * process. It does NOT prove persistence across process death (the PID
 * exit/relaunch assertions are a separate D01.3 slice), and it makes no
 * network claim.
 */
@RunWith(AndroidJUnit4::class)
@ProductionWired
class ProductionFilePersistenceTest {

    companion object {
        private const val PROOF_SOURCE = "LIBRIVOX"

        /**
         * Two supported persisted values for the skip interval (Int via
         * `intPreferencesKey`). The case writes whichever DIFFERS from the
         * fixture's actual starting value - on a reused fixture whose value
         * is already one of them, the other is picked, so the write can never
         * be a no-op that would "verify" stale bytes.
         */
        private const val PROOF_SKIP_A = 45
        private const val PROOF_SKIP_B = 30
    }

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun requireProductionApplication() {
        ProdwiredGraph.requireProductionApplication()
    }

    @Test
    fun roomWriteLandsInTheRealDatabaseFileAndANewConnectionReadsItBack() = runTest {
        val graph = ProdwiredGraph.fromContext()
        val dao = graph.bookDao()

        // Unique per-run identity: a FIXED row id could hide a no-op write on
        // a reused fixture - cacheMetadata goes through insertOrIgnore, so a
        // leftover row from an earlier run would keep the stale title and the
        // read-back would pass without this run's write having landed. The
        // UUID (also embedded in the title) makes every run's row provably
        // its own.
        val proofId = "prodwire-" + java.util.UUID.randomUUID()
        val proofTitle = "Prodwire file-backed proof $proofId"
        val book = BookEntity(
            id = proofId,
            source = PROOF_SOURCE,
            title = proofTitle,
            author = "Prodwire",
            genre = null,
            description = null,
            coverUrl = null,
            durationMs = null,
        )

        // The independent file-backed connection does triple duty: prior
        // absence, post-write read-back and post-clean absence - every claim
        // is checked against the FILE, not the running singleton's memory.
        val independent = Room.databaseBuilder(
            context,
            ReadAloudDatabase::class.java,
            ReadAloudDatabase.NAME,
        ).build()
        try {
            assertNull(
                "The per-run proof row $proofId already exists in the database " +
                    "file - the run identity is not unique (fixture leftover)",
                independent.bookDao().getById(proofId, PROOF_SOURCE),
            )

            // Production write path (the same entry the metadata cache uses).
            dao.cacheMetadata(book)

            val dbFile = context.getDatabasePath(ReadAloudDatabase.NAME)
            assertTrue(
                "The production database file $dbFile does not exist on disk",
                dbFile.exists(),
            )
            assertNotEquals(0L, dbFile.length())

            val readBack = independent.bookDao().getById(proofId, PROOF_SOURCE)
            assertEquals(
                "The row written by THIS run is not in the database file",
                proofTitle,
                readBack?.title,
            )
        } finally {
            // The case cleans its own row - and proves the cleanup through
            // the file, so a reused fixture never inherits this run's row.
            dao.delete(proofId, PROOF_SOURCE)
            assertNull(
                "The proof row $proofId survived the cleanup",
                independent.bookDao().getById(proofId, PROOF_SOURCE),
            )
            independent.close()
        }
    }

    @Test
    fun settingsWriteLandsInTheRealDataStoreFileOnDisk() = runTest {
        val graph = ProdwiredGraph.fromContext()
        val repo = graph.settingsRepository()
        val settingsFile = File(context.filesDir, "datastore/settings.preferences_pb")

        // Remember the prior value so the finally restores whatever the
        // fixture held before this case (fresh fixture: the default; reused
        // fixture: whatever a previous run left). The proof value is picked
        // to DIFFER from it - a no-op write onto stale bytes would prove
        // nothing.
        val prior = repo.settings.first().skipIntervalSeconds
        val proof = if (prior == PROOF_SKIP_A) PROOF_SKIP_B else PROOF_SKIP_A
        assertTrue(
            "The proof value must differ from the starting value (prior=$prior)",
            proof != prior,
        )
        try {
            // Production write path; DataStore's edit returns only after the
            // atomic file write completed.
            repo.setSkipIntervalSeconds(proof)

            assertTrue(
                "The settings DataStore file $settingsFile does not exist on disk",
                settingsFile.exists(),
            )
            val raw = settingsFile.readBytes().toString(Charsets.ISO_8859_1)
            assertTrue(
                "The settings file on disk does not carry the written key",
                raw.contains("skip_interval_seconds"),
            )

            // Independent decode of the ACTUAL STORED VALUE: copy the written
            // bytes to a temp file and decode them with the real DataStore
            // codec through a fresh factory instance - not the app's
            // in-memory store. The key name mirrors the private
            // SettingsRepositoryImpl.KEY_SKIP_INTERVAL; drift fails loudly
            // as a null decode below.
            val decodedFile = File(context.cacheDir, "prodwire-settings-decode.preferences_pb")
            settingsFile.copyTo(decodedFile, overwrite = true)
            val decodeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val decoded = PreferenceDataStoreFactory.create(
                    scope = decodeScope,
                    produceFile = { decodedFile },
                ).data.first()[intPreferencesKey("skip_interval_seconds")]
                assertEquals(
                    "The bytes on disk do not decode to the written value " +
                        "(wrote $proof over prior $prior)",
                    proof,
                    decoded,
                )
            } finally {
                decodeScope.cancel()
                decodedFile.delete()
            }
        } finally {
            // Restore the prior setting so the run leaves the store as found.
            repo.setSkipIntervalSeconds(prior)
            assertEquals(
                prior,
                repo.settings.first().skipIntervalSeconds,
            )
        }
    }
}
