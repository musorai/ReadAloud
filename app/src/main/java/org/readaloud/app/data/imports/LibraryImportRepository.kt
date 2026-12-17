package org.readaloud.app.data.imports

import androidx.room.withTransaction
import javax.inject.Inject
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import org.readaloud.app.data.local.db.ReadAloudDatabase
import org.readaloud.app.data.local.db.entity.LibraryImportBatch
import org.readaloud.app.data.local.db.entity.LibraryImportItem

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

class LibraryImportRepository @Inject constructor(private val database: ReadAloudDatabase) {
    private val dao = database.libraryImportDao()

    val books = dao.observeActiveItems().map { rows ->
        rows.map { Json.decodeFromString<ImportedBook>(it.payload) }
    }
    val latestBatch = dao.observeLatestBatch()

    suspend fun preview(
        file: ParsedLibraryFile,
        mapping: Map<ImportColumn, Int>,
        selectedConflicts: Set<ImportedBook> = emptySet(),
    ): LibraryImportPreview {
        val (incoming, rejected) = file.read(mapping)
        val current = dao.activeItems().filter { it.source == SOURCE }.associateBy { it.library to it.identity }
        val additions = mutableListOf<ImportedBook>()
        val updates = mutableListOf<ImportedBook>()
        val conflicts = mutableListOf<LibraryImportConflict>()
        val reviewedRevisions = mutableMapOf<Pair<String, String>, Long>()
        var duplicates = 0
        for ((key, records) in incoming.groupBy { it.library to it.identity() }) {
            val distinct = records.distinct()
            val active = current[key]
            val previous = active?.let { Json.decodeFromString<ImportedBook>(it.payload) }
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
        val batchId = dao.insertBatch(LibraryImportBatch(source = SOURCE, importedAt = System.currentTimeMillis()))
        dao.insertItems((current.additions + current.updates).map { book ->
            LibraryImportItem(batchId, book.library, book.identity(), Json.encodeToString(ImportedBook.serializer(), book))
        })
        LibraryImportResult.Saved(batchId)
    }

    suspend fun undo(batchId: Long) = dao.undo(batchId)

    private companion object {
        const val SOURCE = "CSV"
    }
}
