// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "library_import_batches")
data class LibraryImportBatch(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val source: String,
    val importedAt: Long,
    val undone: Boolean = false,
)

@Entity(
    tableName = "library_import_items",
    primaryKeys = ["batchId", "library", "identity"],
    foreignKeys = [
        ForeignKey(
            entity = LibraryImportBatch::class,
            parentColumns = ["id"],
            childColumns = ["batchId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["library", "identity"])],
)
data class LibraryImportItem(
    val batchId: Long,
    val library: String,
    val identity: String,
    val payload: String,
    @ColumnInfo(defaultValue = "0") val deleted: Boolean = false,
)

data class ActiveLibraryImportItem(
    val batchId: Long,
    val source: String,
    val library: String,
    val identity: String,
    val payload: String,
)

@Entity(tableName = "library_book_edits", primaryKeys = ["source", "library", "identity"])
@kotlinx.serialization.Serializable
data class LibraryBookEdit(
    val source: String,
    val library: String,
    val identity: String,
    val completion: String? = null,
    val rating: Int? = null,
    val hasRatingOverride: Boolean = false,
    val linkedRecording: String? = null,
)

data class PersonalLibraryItem(
    val source: String,
    val library: String,
    val identity: String,
    val payload: String,
    val completion: String?,
    val rating: Int?,
    val hasRatingOverride: Boolean,
    val linkedRecording: String?,
)
