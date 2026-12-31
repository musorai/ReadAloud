// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui

import android.content.ContentValues
import android.content.Intent
import android.provider.MediaStore
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.MainActivity
import org.readaloud.app.data.imports.LibraryCsv
import org.readaloud.app.data.imports.LibraryFiles
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.ui.screens.mybooks.ImportBooksTags

@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
class LibraryImportE2ETest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun reset() = FakeHolder.reset()

    @Test
    fun bothLibraryEntriesOpenTheSameImporterAndCancelReturnsToTheirOrigin() {
        composeRule.onNodeWithTag("nav.library").performClick()
        composeRule.onNodeWithTag("library.importBooks").performClick()
        composeRule.awaitTag(ImportBooksTags.CHOOSE)
        composeRule.onNodeWithTag("nav.back").performClick()
        composeRule.onNodeWithTag("library.myBooks").performClick()
        composeRule.awaitTag("myBooks.import")
        composeRule.onNodeWithTag("myBooks.import").performClick()
        composeRule.awaitTag(ImportBooksTags.CHOOSE)
        composeRule.onNode(hasScrollAction())
            .performScrollToNode(hasTestTag(ImportBooksTags.CANCEL))
        composeRule.onNodeWithTag(ImportBooksTags.CANCEL).performClick()
        composeRule.awaitTag("myBooks.search")
    }

    @Test
    fun sharedContentFileIsReadOnlyUntilConfirmationAndCanBeUndone() =
        importSharedFile("text/csv", LibraryCsv.TEMPLATE)

    @Test
    fun sharedJsonUsesTheSamePreviewCommitAndUndoJourney() =
        importSharedFile("application/json", LibraryFiles.JSON_TEMPLATE)

    @Test
    fun sharedGoodreadsUsesTheSamePreviewCommitAndUndoJourney() = importSharedFile(
        "text/csv",
        "Book Id,Title,Author,My Rating,Exclusive Shelf,Date Read\n42,The Glass Observatory,Mira Vale,5,read,2025/03/01",
    )

    @Test
    fun sharedAudibleArchiveUsesTheSamePreviewCommitAndUndoJourney() {
        val archive = ByteArrayOutputStream()
        ZipOutputStream(archive).use { zip ->
            zip.putNextEntry(ZipEntry("Library/Library.csv"))
            zip.write("ASIN,Title,Authors,Narrators\nB012345678,The Glass Observatory,Mira Vale,Sam Bell".toByteArray())
            zip.closeEntry()
        }
        importSharedFile("application/zip", archive.toByteArray())
    }

    @Test
    fun importedSeriesOpensLocallyAndReturnsToTheSameRow() = importSharedFile(
        "text/csv",
        "title,author,id,series,series_position\nThe Glass Observatory,Mira Vale,one,Starlight,2",
        afterImport = {
            composeRule.onNodeWithText("Starlight · 2").performClick()
            composeRule.onNodeWithText("Selected volume").assertExists()
            composeRule.onNodeWithText("2 · The Glass Observatory · Mira Vale").performClick()
            composeRule.awaitTag("myBooks.detail")
            composeRule.onNodeWithTag("nav.back").performClick()
            composeRule.onNodeWithText("Selected volume").assertExists()
            composeRule.onNodeWithText("OK").performClick()
            composeRule.awaitTag("myBooks.row")
        },
    )

    @Test
    fun collectionFiltersCombineAndEditsSurviveReturningFromBook() = importSharedFile(
        "text/csv",
        "title,author,id,format,status\nThe Glass Observatory,Mira Vale,one,ebook,unread",
        afterImport = {
            composeRule.onNodeWithTag("myBooks.row").performClick()
            composeRule.awaitTag("myBooks.detail")
            composeRule.onNodeWithTag("myBooks.detail.status").performClick()
            composeRule.onNodeWithText("Finished").performClick()
            composeRule.onNodeWithTag("myBooks.detail.rating").performClick()
            composeRule.onNodeWithText("4 stars").performClick()
            composeRule.onNodeWithTag("nav.back").performClick()
            composeRule.awaitTag("myBooks.row")
            composeRule.onNodeWithTag("myBooks.search").performTextInput("Vale Observatory")
            composeRule.onNodeWithTag("myBooks.filter.format").performClick()
            composeRule.onNodeWithText("Audiobook").performClick()
            composeRule.onNodeWithText("No matching books.").assertExists()
            composeRule.onNodeWithTag("myBooks.filter.format").performClick()
            composeRule.onNodeWithText("Ebook").performClick()
            composeRule.awaitTag("myBooks.row")
            composeRule.onNodeWithTag("myBooks.filter.stars").performClick()
            composeRule.onNodeWithText("4 stars").performClick()
            composeRule.awaitTag("myBooks.row")
            composeRule.onNodeWithText("Clear filters").performClick()
        },
    )

    @Test
    fun changingTheConsentDraftAndCancellingLeavesPrivateTitlesUnsubmitted() = importSharedFile(
        "text/csv",
        LibraryCsv.TEMPLATE,
        afterImport = {
            composeRule.onNodeWithTag("myBooks.scan.open").performClick()
            composeRule.onNodeWithTag("myBooks.scan.allow").assertIsNotEnabled()
            composeRule.onNodeWithTag("myBooks.scan.source.LIBRIVOX").performClick()
            composeRule.onNodeWithText("Cancel").performClick()
            composeRule.onNodeWithText("Public catalogue scan is off").assertExists()
            assertTrue(runBlocking { FakeHolder.database.libraryAudioDao().policy() == null })
        },
    )

    private fun importSharedFile(mimeType: String, text: String, afterImport: () -> Unit = {}) =
        importSharedFile(mimeType, text.toByteArray(), afterImport)

    private fun importSharedFile(mimeType: String, content: ByteArray, afterImport: () -> Unit = {}) {
        val activity = composeRule.activity
        val resolver = activity.contentResolver
        val uri = checkNotNull(resolver.insert(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "readaloud-import-fixture-${System.nanoTime()}.txt")
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            },
        ))
        try {
            checkNotNull(resolver.openOutputStream(uri)).use { stream ->
                stream.write(content)
            }
            composeRule.runOnUiThread {
                activity.startActivity(Intent(activity, MainActivity::class.java).apply {
                    action = Intent.ACTION_SEND
                    type = mimeType
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                })
            }
            composeRule.awaitTag(ImportBooksTags.PREVIEW)
            assertTrue(runBlocking { FakeHolder.database.libraryImportDao().activeItems().isEmpty() })
            composeRule.onNodeWithTag(ImportBooksTags.CONFIRM).performScrollTo().performClick()

            composeRule.awaitTag("myBooks.row")
            composeRule.onNodeWithText("The Glass Observatory").assertExists()
            afterImport()
            composeRule.awaitTag("myBooks.undo")
            composeRule.onNode(hasScrollAction())
                .performScrollToNode(hasTestTag("myBooks.undo"))
            composeRule.onNodeWithTag("myBooks.undo").performClick()
            composeRule.onNodeWithTag("myBooks.confirmUndo").performClick()
            composeRule.waitUntil(timeoutMillis = 5_000) {
                runBlocking { FakeHolder.database.libraryImportDao().activeItems().isEmpty() }
            }
        } finally {
            resolver.delete(uri, null, null)
        }
    }
}
