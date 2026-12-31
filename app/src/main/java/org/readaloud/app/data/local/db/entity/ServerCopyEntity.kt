// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "server_copies")
data class ServerCopyEntity(
    @PrimaryKey @ColumnInfo(name = "book_key") val bookKey: String,
    @ColumnInfo(name = "item_id") val itemId: String? = null,
    val status: String,
    @ColumnInfo(name = "copied_at") val copiedAt: Long? = null,
    @ColumnInfo(name = "book_id") val bookId: String = "",
    val source: String = "",
    val title: String = "",
    val author: String = "",
)