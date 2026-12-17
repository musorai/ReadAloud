package org.readaloud.app.data.local.db.entity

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
)

data class ActiveLibraryImportItem(
    val batchId: Long,
    val source: String,
    val library: String,
    val identity: String,
    val payload: String,
)
