// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.imports

import androidx.room.withTransaction
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import org.readaloud.app.data.local.db.ReadAloudDatabase
import org.readaloud.app.data.local.db.entity.LibraryBookEdit
import org.readaloud.app.data.local.db.entity.LibraryImportBatch
import org.readaloud.app.data.local.db.entity.LibraryImportItem
import org.readaloud.app.domain.model.persistedJson

data class LibraryImportConflict(
    val existing: ImportedBook?,
    val candidates: List<ImportedBook>,
    val selected: ImportedBook?,
)

data class LibraryImportPreview(
    val additions: List<ImportedBook>,
    val updates: List<ImportedBook>,
    val duplicates: Int,
    val conflicts: List<LibraryImportConflict>,
    val reviewedRevisions: Map<Pair<String, String>, Long>,
    val rejected: List<RejectedImportRow>,
) {
    val writeCount: Int get() = additions.size + updates.size
}

sealed interface LibraryImportResult {
    data class Saved(val batchId: Long) : LibraryImportResult
    data class Changed(val current: LibraryImportPreview) : LibraryImportResult
}

class LibraryImportRepository @Inject constructor(
    private val database: ReadAloudDatabase,
    private val json: Json = persistedJson,
) {
    private val dao = database.libraryImportDao()
    private val _skippedMalformedHoldings = MutableStateFlow(0)
    val skippedMalformedHoldings = _skippedMalformedHoldings.asStateFlow()

    val holdings = dao.observeCollection().map { rows ->
        var skipped = 0
        val decoded = rows.mapNotNull { row ->
            runCatching {
                LibraryHolding(
                    key = LibraryHoldingKey(LibraryFileFormat.valueOf(row.source), row.library, row.identity),
                    book = json.decodeFromString<ImportedBook>(row.payload),
                    completionOverride = row.completion?.let(LibraryReadingStatus::valueOf),
                    ratingOverride = row.rating,
                    hasRatingOverride = row.hasRatingOverride,
                    linkedRecording = row.linkedRecording?.let {
                        runCatching { json.decodeFromString<LibraryAudioOption>(it) }.getOrNull()
                    },
                )
            }.getOrElse {
                skipped++
                null
            }
        }
        _skippedMalformedHoldings.value = skipped
        decoded
    }
    val books = holdings.map { rows -> rows.map(LibraryHolding::book) }

    suspend fun setCompletion(key: LibraryHoldingKey, status: LibraryReadingStatus?) = edit(key) {
        it.copy(completion = status?.name)
    }

    suspend fun setRating(key: LibraryHoldingKey, stars: Int?) = edit(key) {
        require(stars == null || stars in 1..5)
        it.copy(rating = stars, hasRatingOverride = true)
    }

    suspend fun setLinkedRecording(key: LibraryHoldingKey, recording: LibraryAudioOption?) = edit(key) {
        it.copy(linkedRecording = recording?.let { option -> json.encodeToString(option) })
    }

    suspend fun restoreImportedRating(key: LibraryHoldingKey) = edit(key) {
        it.copy(rating = null, hasRatingOverride = false)
    }

    private suspend fun edit(key: LibraryHoldingKey, update: (LibraryBookEdit) -> LibraryBookEdit) {
        database.withTransaction {
            val source = key.source.name
            val previous = dao.getEdit(source, key.library, key.identity)
                ?: LibraryBookEdit(source, key.library, key.identity)
            val next = update(previous)
            if (next.completion == null && !next.hasRatingOverride && next.linkedRecording == null) {
                dao.deleteEdit(source, key.library, key.identity)
            } else {
                dao.saveEdit(next)
            }
        }
    }
    val latestBatch = dao.observeLatestBatch()

    suspend fun preview(
        file: ParsedLibraryFile,
        mapping: Map<ImportColumn, Int>,
        selectedConflicts: Set<ImportedBook> = emptySet(),
    ): LibraryImportPreview {
        val (incoming, rejected) = file.read(mapping)
        val current = dao.activeItems().filter { it.source == file.format.name }.associateBy { it.library to it.identity }
        val additions = mutableListOf<ImportedBook>()
        val updates = mutableListOf<ImportedBook>()
        val conflicts = mutableListOf<LibraryImportConflict>()
        val reviewedRevisions = mutableMapOf<Pair<String, String>, Long>()
        var duplicates = 0
        for ((key, records) in incoming.groupBy { it.library to it.identity() }) {
            val distinct = records.distinct()
            val active = current[key]
            val previous = active?.let {
                runCatching { json.decodeFromString<ImportedBook>(it.payload) }.getOrNull()
            }
            if (active != null) reviewedRevisions[key] = active.batchId
            duplicates += records.size - distinct.size

            val single = distinct.singleOrNull()
            val automaticallyAccepted = single != null && (
                previous == null || previous == single ||
                    (previous.updatedOn.isNotEmpty() && single.updatedOn > previous.updatedOn)
                )
            val chosen = if (automaticallyAccepted) single else {
                val selected = distinct.singleOrNull { it in selectedConflicts }
                conflicts += LibraryImportConflict(previous, distinct, selected)
                selected
            }
            when {
                chosen == null -> Unit
                previous == null -> additions += chosen
                previous == chosen -> duplicates++
                else -> updates += chosen
            }
        }
        return LibraryImportPreview(additions, updates, duplicates, conflicts, reviewedRevisions, rejected)
    }

    suspend fun commit(
        file: ParsedLibraryFile,
        mapping: Map<ImportColumn, Int>,
        expected: LibraryImportPreview,
    ): LibraryImportResult = database.withTransaction {
        val chosen = expected.conflicts.mapNotNull { it.selected }.toSet()
        val current = preview(file, mapping, chosen)
        if (current != expected || current.writeCount == 0) {
            return@withTransaction LibraryImportResult.Changed(current)
        }
        val batchId = dao.insertBatch(LibraryImportBatch(source = file.format.name, importedAt = System.currentTimeMillis()))
        dao.insertItems((current.additions + current.updates).map { book ->
            LibraryImportItem(batchId, book.library, book.identity(), json.encodeToString(ImportedBook.serializer(), book))
        })
        LibraryImportResult.Saved(batchId)
    }

    suspend fun undo(batchId: Long) = dao.undo(batchId)

}
