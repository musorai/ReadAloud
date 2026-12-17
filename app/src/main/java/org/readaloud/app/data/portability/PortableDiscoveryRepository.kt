package org.readaloud.app.data.portability

import androidx.room.withTransaction
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import org.readaloud.app.data.imports.ImportedBook
import org.readaloud.app.data.imports.LibraryFileFormat
import org.readaloud.app.data.imports.LibraryReadingStatus
import org.readaloud.app.data.local.db.ReadAloudDatabase
import org.readaloud.app.data.local.db.entity.FollowEntity
import org.readaloud.app.data.local.db.entity.LibraryBookEdit
import org.readaloud.app.data.local.db.entity.LibraryImportBatch
import org.readaloud.app.data.local.db.entity.LibraryImportItem
import org.readaloud.app.data.local.db.entity.PlaybackPositionEntity
import org.readaloud.app.data.local.db.entity.PortableRestoreJournal
import org.readaloud.app.data.local.db.entity.RecommendationFeedbackEventEntity
import org.readaloud.app.data.local.db.entity.WorkStateEntity
import org.readaloud.app.data.local.prefs.PortablePreferences
import org.readaloud.app.data.local.toDomain
import org.readaloud.app.data.local.toEntity
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.FollowEntityType

class StaleRestoreException : IllegalStateException("The library changed since preview")

@Singleton
class PortableDiscoveryRepository @Inject constructor(
    private val database: ReadAloudDatabase,
    private val preferences: PortablePreferences,
) {
    private val writing = Mutex()
    private val library = database.libraryImportDao()
    private val journal = database.portableRestoreDao()
    private val abs = BookSource.ABS_SERVER.name

    suspend fun values(): Map<String, JsonElement> = writing.withLock {
        finishPending()
        database.withTransaction { collect() }
    }

    suspend fun recoverPendingRestore() = writing.withLock { finishPending() }

    fun previewImport(local: Map<String, JsonElement>, imported: PortableSnapshot): PortableMerge {
        validate(imported)
        // A manual file is additive unless the listener chooses a different
        // value for an existing record. Sync tombstones belong to the server lineage.
        val incoming = imported.copy(records = imported.records.filterValues { it.value != null })
        return mergePortable(PortableSnapshot(), PortableSnapshot().update(local), incoming)
    }

    suspend fun apply(expected: Map<String, JsonElement>, target: PortableSnapshot) = writing.withLock {
        validate(target)
        finishPending()
        database.withTransaction {
            val local = collect()
            if (local != expected) throw StaleRestoreException()
            val desired = target.values()
            val changes = (local.keys + desired.keys).mapNotNull { key ->
                val from = local[key]
                val to = desired[key]
                if (from == to) null else Change(key, from, to)
            }
            val prefChanges = changes.filter { preferences.handles(it.key) }.associate { it.key to it.after }
            preferences.validate(prefChanges)
            applyRoom(changes.filterNot { preferences.handles(it.key) })
            if (prefChanges.isNotEmpty()) journal.save(PortableRestoreJournal(patch = Json.encodeToString(prefChanges)))
        }
        finishPending()
    }

    internal fun validate(snapshot: PortableSnapshot) {
        require(snapshot.schema == 1)
        val prefRecords = snapshot.records.filterKeys(preferences::handles).mapValues { it.value.value }
        preferences.validate(prefRecords)
        snapshot.records.filterKeys { !preferences.handles(it) }.forEach { (key, record) ->
            val name = key.substringAfter('|', "")
            record.value?.let { value ->
                when (key.substringBefore('|')) {
                    "holding" -> {
                        val book = Json.decodeFromJsonElement<ImportedBook>(value)
                        val (source, library, identity) = holdingKey(name)
                        require(source.isNotBlank() && book.library == library && book.identity() == identity && book.title.isNotBlank())
                    }
                    "edit" -> {
                        val edit = Json.decodeFromJsonElement<LibraryBookEdit>(value)
                        require(name == id(edit.source, edit.library, edit.identity))
                        holdingKey(name)
                        require(edit.completion == null || LibraryReadingStatus.entries.any { it.name == edit.completion })
                        require(edit.rating == null || edit.rating in 1..5)
                        edit.linkedRecording?.let {
                            require(Json.decodeFromString<org.readaloud.app.data.imports.LibraryAudioOption>(it).id.isNotBlank())
                        }
                    }
                    "position" -> {
                        val item = Json.decodeFromJsonElement<PortablePosition>(value)
                        validateBook(name, item.book)
                        require(item.position.positionMs >= 0 && item.position.bookId == item.book.id &&
                            item.position.bookSource == item.book.source.name)
                    }
                    "bookmark" -> validateBook(name, Json.decodeFromJsonElement(value))
                    "read" -> require(Json.decodeFromJsonElement<WorkStateEntity>(value).workKey == name)
                    "follow" -> {
                        val follow = Json.decodeFromJsonElement<FollowEntity>(value)
                        require(follow.type != FollowEntityType.AVAILABILITY_FOUND.name &&
                            FollowEntityType.fromStored(follow.type) != null && BookSource.entries.any { it.name == follow.source && it.name != abs } &&
                            follow.id == name && name == "${follow.type}:${follow.source}:${follow.externalId}")
                    }
                    "feedback" -> require(Json.decodeFromJsonElement<RecommendationFeedbackEventEntity>(value).id == name)
                    else -> error("Unknown backup record kind")
                }
            } ?: require(key.substringBefore('|') in ROOM_KINDS)
        }
    }

    private suspend fun finishPending() {
        val entry = journal.pending() ?: return
        preferences.apply(Json.decodeFromString(entry.patch))
        journal.clear()
    }

    private suspend fun collect(): Map<String, JsonElement> = buildMap {
        putAll(preferences.values())
        library.activeItems().forEach { row ->
            put("holding|${id(row.source, row.library, row.identity)}", Json.parseToJsonElement(row.payload))
        }
        library.allEdits().forEach { entry ->
            put("edit|${id(entry.source, entry.library, entry.identity)}", Json.encodeToJsonElement(entry))
        }
        database.workStateDao().observeAll().first().filterNot { it.workKey.startsWith("rec:$abs:") }.forEach { entry ->
            put("read|${entry.workKey}", Json.encodeToJsonElement(entry))
        }
        database.followDao().observeAll().first().filter { it.source != abs }.forEach { entry ->
            put("follow|${entry.id}", Json.encodeToJsonElement(entry))
        }
        database.recommendationFeedbackDao().all().filterNot { it.targetKey.startsWith("$abs:") }.forEach { entry ->
            put("feedback|${entry.id}", Json.encodeToJsonElement(entry))
        }
        val books = database.bookDao()
        database.playbackPositionDao().observeAll().first().filter { it.bookSource != abs }.forEach { position ->
            val book = books.getById(position.bookId, position.bookSource)?.toDomain()?.portable() ?: return@forEach
            put("position|${id(book.source.name, book.id)}", Json.encodeToJsonElement(PortablePosition(book, position)))
        }
        books.observeBookmarks().first().filter { it.source != abs }.forEach { row ->
            put("bookmark|${id(row.source, row.id)}", Json.encodeToJsonElement(row.toDomain().portable()))
        }
    }

    private suspend fun applyRoom(changes: List<Change>) {
        val batches = mutableMapOf<String, Long>()
        for ((key, before, after) in changes) {
            val name = key.substringAfter('|')
            when (key.substringBefore('|')) {
                "holding" -> {
                    val (source, collection, identity) = holdingKey(name)
                    val batch = batches[source] ?: library.insertBatch(
                        LibraryImportBatch(source = source, importedAt = System.currentTimeMillis()),
                    ).also { batches[source] = it }
                    library.insertItems(listOf(LibraryImportItem(
                        batch, collection, identity, after?.toString() ?: "{}", deleted = after == null,
                    )))
                }
                "edit" -> if (after == null) {
                    val (source, collection, identity) = holdingKey(name)
                    library.deleteEdit(source, collection, identity)
                } else library.saveEdit(Json.decodeFromJsonElement(after))
                "read" -> if (after == null) database.workStateDao().delete(name)
                else database.workStateDao().upsert(Json.decodeFromJsonElement(after))
                "follow" -> if (after == null && before != null) {
                    val item = Json.decodeFromJsonElement<FollowEntity>(before)
                    database.followDao().delete(item.type, item.source, item.externalId)
                } else if (after != null) database.followDao().upsert(Json.decodeFromJsonElement(after))
                "feedback" -> {
                    database.recommendationFeedbackDao().deleteById(name)
                    if (after != null) database.recommendationFeedbackDao().insert(Json.decodeFromJsonElement(after))
                }
                "position" -> if (after == null && before != null) {
                    val item = Json.decodeFromJsonElement<PortablePosition>(before)
                    database.playbackPositionDao().deletePortable(item.book.id, item.book.source.name)
                } else if (after != null) {
                    val item = Json.decodeFromJsonElement<PortablePosition>(after)
                    database.bookDao().insertOrIgnore(item.book.portable().toEntity())
                    database.playbackPositionDao().upsert(item.position)
                }
                "bookmark" -> {
                    val book = Json.decodeFromJsonElement<Book>(after ?: checkNotNull(before)).portable()
                    if (after != null) database.bookDao().insertOrIgnore(book.toEntity())
                    database.bookDao().setBookmarked(book.id, book.source.name, after != null)
                }
                else -> error("Unknown backup record kind")
            }
        }
    }

    private fun Book.portable() = copy(
        coverUrl = null, url = null, description = null, rating = null, ratingCount = null,
        listenersCount = null, reviewCount = null, offlineMetadata = true,
    )

    private fun validateBook(name: String, book: Book) {
        require(book.source != BookSource.ABS_SERVER && book.id.isNotBlank() && id(book.source.name, book.id) == name)
    }

    private fun holdingKey(name: String): List<String> = Json.decodeFromString<List<String>>(name).also {
        require(it.size == 3 && LibraryFileFormat.entries.any { format -> format.name == it[0] } && it[2].isNotBlank())
    }

    private fun id(vararg parts: String) = Json.encodeToString(parts.toList())

    private data class Change(val key: String, val before: JsonElement?, val after: JsonElement?)

    @Serializable
    private data class PortablePosition(val book: Book, val position: PlaybackPositionEntity)

    private companion object {
        val ROOM_KINDS = setOf("holding", "edit", "position", "bookmark", "read", "follow", "feedback")
    }
}
