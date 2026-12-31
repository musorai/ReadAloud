// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.imports

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.data.local.db.ReadAloudDatabase
import org.readaloud.app.data.local.db.entity.LibraryImportBatch
import org.readaloud.app.data.local.db.entity.LibraryImportItem
import org.readaloud.app.data.repository.OfflineCatalogue
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoveryQuery
import org.readaloud.app.domain.model.DiscoverySourceMode
import org.readaloud.app.domain.model.RecordingConstraints
import org.readaloud.app.testing.FakeSettingsRepository
import org.readaloud.app.ui.screens.home.isHomeFavouriteRating

@RunWith(AndroidJUnit4::class)
class Phase0LocalDecodeTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun unknownPayloadFieldsDoNotCrashCollection() = runBlocking {
        database { db ->
            val settings = FakeSettingsRepository().state.value.copy(
                enabledSources = listOf(BookSource.LIBRIVOX.name),
                discoverySourceMode = DiscoverySourceMode.EXPLICIT,
            )
            val catalogue = OfflineCatalogue(db)
            val partition = catalogue.partition(BookSource.LIBRIVOX, settings)!!
            val book = Book("known", BookSource.LIBRIVOX, "Known", "Author")
            catalogue.record(BookSource.LIBRIVOX, partition, listOf(book))
            val stored = db.offlineCatalogueDao().find(BookSource.LIBRIVOX.name, partition, book.id)!!
            db.offlineCatalogueDao().store(listOf(stored.copy(payload = stored.payload.dropLast(1) + ""","futureField":true}""")))
            assertEquals(book.id, catalogue.find(BookSource.LIBRIVOX, book.id, settings)?.id)
            assertEquals(book.id, catalogue.read(
                BookSource.LIBRIVOX, partition, DiscoveryQuery(languagesAll = true), settings, 0,
            ).books.single().id)

            val batch = db.libraryImportDao().insertBatch(LibraryImportBatch(source = "CSV", importedAt = 1L))
            db.libraryImportDao().insertItems(listOf(LibraryImportItem(
                batch, "Personal", "id:one", """{"title":"One","author":"Author","externalId":"one","futureField":1}""",
            )))
            assertEquals("One", LibraryImportRepository(db).holdings.first().single().book.title)
        }
    }

    @Test
    fun badConstraintsNeverWidenToAllSources() {
        val decoded = RecordingConstraints.decode("""{"sources":"broken"}""")
        val book = Book("any", BookSource.LIBRIVOX, "Any", "Author")
        assertFalse(decoded.matches(book))
        assertFalse(RecordingConstraints.decode(decoded.encode()).matches(book))
        assertTrue(RecordingConstraints.decode("""{"sources":["LIBRIVOX"],"futureField":1}""").matches(book))
    }

    @Test
    fun malformedLinkedRecordingIsSkippedWithoutLosingHolding() = runBlocking {
        database { db ->
            val repository = LibraryImportRepository(db)
            val file = LibraryCsv.parse("title,author,id\nOne,Author,one\nTwo,Author,two".byteInputStream())
            repository.commit(file, file.defaultMapping, repository.preview(file, file.defaultMapping))
            val first = repository.holdings.first().single { it.book.externalId == "one" }
            repository.setLinkedRecording(first.key, LibraryAudioOption("audio", BookSource.LIBRIVOX, "Audio", null))
            val edit = db.libraryImportDao().getEdit("CSV", first.key.library, first.key.identity)!!
            db.libraryImportDao().saveEdit(edit.copy(linkedRecording = "{broken"))
            db.openHelper.writableDatabase.execSQL(
                "UPDATE library_import_items SET payload = '{broken' WHERE identity = 'id:two'",
            )
            val holdings = repository.holdings.first()
            assertEquals(listOf("one"), holdings.map { it.book.externalId })
            assertNull(holdings.single().linkedRecording)
            assertEquals(1, repository.skippedMalformedHoldings.value)
            assertEquals(2, db.libraryImportDao().activeItems().size)
        }
    }

    @Test
    fun fiveStarSchedulingAndHomeFavouritesUseNumericComparisons() = runBlocking {
        database { db ->
            val repository = LibraryImportRepository(db)
            val file = LibraryCsv.parse("title,author,id,rating\nFive,Author,one,5".byteInputStream())
            repository.commit(file, file.defaultMapping, repository.preview(file, file.defaultMapping))
            assertEquals(5f, repository.holdings.first().single().rating)
        }
        assertTrue(isFiveStarSchedulingRating(5))
        assertTrue(isFiveStarSchedulingRating(5f))
        assertFalse(isFiveStarSchedulingRating(3.75f))
        assertTrue(isHomeFavouriteRating(5f))
        assertTrue(isHomeFavouriteRating(4))
        assertFalse(isHomeFavouriteRating(3.75f))
    }

    private suspend fun database(block: suspend (ReadAloudDatabase) -> Unit) {
        val db = Room.inMemoryDatabaseBuilder(context, ReadAloudDatabase::class.java).build()
        try {
            block(db)
        } finally {
            db.close()
        }
    }
}
