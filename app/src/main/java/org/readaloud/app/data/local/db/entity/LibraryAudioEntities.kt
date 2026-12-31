// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.db.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "library_scan_policy")
data class LibraryScanPolicy(
    @PrimaryKey val id: Int = 0,
    val generation: String,
    val state: String,
    val recipients: String,
    val eligibility: String,
    val wifiOnly: Boolean,
    val checked: Int = 0,
    val total: Int = 0,
    val lastScan: Long? = null,
)

@Entity(tableName = "library_audio_results", primaryKeys = ["holdingId", "recipient"])
data class LibraryAudioResult(
    val holdingId: String,
    val recipient: String,
    val generation: String,
    val checkedAt: Long,
    val basis: String,
    val state: String,
    val recordings: String,
)
