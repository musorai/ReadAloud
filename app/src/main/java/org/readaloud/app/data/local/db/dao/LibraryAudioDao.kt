// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.db.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import org.readaloud.app.data.local.db.entity.LibraryAudioResult
import org.readaloud.app.data.local.db.entity.LibraryScanPolicy

@Dao
interface LibraryAudioDao {
    @Query("SELECT * FROM library_scan_policy WHERE id = 0")
    fun observePolicy(): Flow<LibraryScanPolicy?>

    @Query("SELECT * FROM library_scan_policy WHERE id = 0")
    suspend fun policy(): LibraryScanPolicy?

    @Upsert
    suspend fun savePolicy(policy: LibraryScanPolicy)

    @Query("SELECT * FROM library_audio_results")
    fun observeResults(): Flow<List<LibraryAudioResult>>

    @Query("SELECT * FROM library_audio_results")
    suspend fun results(): List<LibraryAudioResult>

    @Upsert
    suspend fun saveResult(result: LibraryAudioResult)

    @Query("DELETE FROM library_audio_results WHERE generation = :generation AND state = 'FAILED'")
    suspend fun clearFailedResults(generation: String)

    @Query("DELETE FROM library_audio_results WHERE recipient != 'ABS_SERVER'")
    suspend fun clearPublicResults()
}
