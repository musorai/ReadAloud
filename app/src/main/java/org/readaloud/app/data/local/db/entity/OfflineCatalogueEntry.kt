// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.db.entity

import androidx.room.Entity
import androidx.room.Index

@Entity(
    tableName = "offline_catalogue",
    primaryKeys = ["source", "account", "recordingId"],
    indices = [Index(value = ["source", "account", "observedAt"])],
)
data class OfflineCatalogueEntry(
    val source: String,
    val account: String,
    val recordingId: String,
    val searchText: String,
    val genres: String,
    val language: String?,
    val observedAt: Long,
    val payload: String,
)
