// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.library

import android.content.res.Configuration
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.util.Locale
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.MainActivity
import org.readaloud.app.data.local.prefs.PortablePreferences
import org.readaloud.app.data.local.toEntity
import org.readaloud.app.data.portability.PortableDiscoveryRepository
import org.readaloud.app.data.portability.PortableSnapshot
import org.readaloud.app.domain.model.DownloadedBook
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.FakeHolderResetRule
import org.readaloud.app.testing.InMemoryPreferencesDataStore
import org.readaloud.app.testing.NotificationPermissionRule
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.testing.fakeBooks
import org.readaloud.app.ui.theme.ReadAloudTheme

@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class LibraryFormatScopeChipsE2ETest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val reset = FakeHolderResetRule()

    @get:Rule(order = 2)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val notificationPermission = NotificationPermissionRule()

    @Test
    fun savedChipUsesLibrarySavedEnAndRuWithIsBookmarkedColumnUnchanged() {
        val saved = fakeBooks[0]
        val unsaved = fakeBooks[1]
        FakeHolder.bookRepository.bookmarkedBooks.value = listOf(saved)
        FakeHolder.bookRepository.bookmarked.add("${saved.source.name}:${saved.id}")
        FakeHolder.downloadRepository.downloads.value = listOf(
            DownloadedBook(unsaved, downloadedChapters = 1, totalChapters = 1, sizeBytes = 1, isPinned = false),
        )

        val locale = mutableStateOf(Locale.ENGLISH)
        setIsolatedComposeContent {
            val libraryViewModel = hiltViewModel<LibraryViewModel>()
            val context = LocalContext.current
            val baseConfiguration = LocalConfiguration.current
            val configuration = remember(locale.value, baseConfiguration) {
                Configuration(baseConfiguration).apply {
                    setLocale(locale.value)
                    setLayoutDirection(locale.value)
                }
            }
            val localizedContext = remember(configuration) { context.createConfigurationContext(configuration) }
            CompositionLocalProvider(
                LocalContext provides localizedContext,
                LocalConfiguration provides configuration,
            ) {
                ReadAloudTheme {
                    LibraryScreen(
                        onBookClick = {},
                        onImportBooks = {},
                        onMyBooks = {},
                        viewModel = libraryViewModel,
                    )
                }
            }
        }

        composeRule.awaitTag("library.filter.saved")
        composeRule.onNodeWithTag("library.filter.saved")
            .assertTextEquals("Saved")
            .assertContentDescriptionEquals("Saved")
            .assertHasClickAction()
            .assertIsNotSelected()
            .performClick()
            .assertIsSelected()
        composeRule.onNodeWithTag("${LibraryTags.ROW}.${saved.source.name}.${saved.id}").assertExists()
        composeRule.onNodeWithTag("${LibraryTags.ROW}.${unsaved.source.name}.${unsaved.id}").assertDoesNotExist()

        composeRule.runOnIdle { locale.value = Locale.forLanguageTag("ru") }
        composeRule.onNodeWithTag("library.filter.saved")
            .assertTextEquals("Сохранённые")
            .assertContentDescriptionEquals("Сохранённые")
            .assertHasClickAction()
            .assertIsSelected()

        runBlocking {
            val database = FakeHolder.database
            database.bookDao().insertOrIgnore(saved.toEntity())
            database.bookDao().setBookmarked(saved.id, saved.source.name, true)
            val columns = mutableListOf<String>()
            database.openHelper.readableDatabase.query("PRAGMA table_info(books)").use { cursor ->
                val nameIndex = cursor.getColumnIndexOrThrow("name")
                while (cursor.moveToNext()) columns += cursor.getString(nameIndex)
            }
            assertTrue("books.is_bookmarked must remain the stored Saved flag", "is_bookmarked" in columns)

            val records = PortableDiscoveryRepository(
                database,
                PortablePreferences(InMemoryPreferencesDataStore()),
            ).values()
            assertTrue(
                "Saved book must be exported under backup kind bookmark",
                records.keys.count { it.startsWith("bookmark|") } == 1,
            )
            val serialized = Json.encodeToString(PortableSnapshot().update(records))
            assertTrue("backup records must retain kind bookmark", serialized.contains("\"bookmark|"))
        }
    }

    private fun setIsolatedComposeContent(content: @androidx.compose.runtime.Composable () -> Unit) {
        val composeView = findComposeView(composeRule.activity.window.decorView)
            ?: error("ComposeView not found on MainActivity")
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().runOnMainSync {
            composeView.setContent { content() }
        }
        composeRule.waitForIdle()
    }

    private fun findComposeView(view: android.view.View?): androidx.compose.ui.platform.ComposeView? {
        if (view == null) return null
        if (view is androidx.compose.ui.platform.ComposeView) return view
        if (view is android.view.ViewGroup) {
            for (index in 0 until view.childCount) {
                return findComposeView(view.getChildAt(index)) ?: continue
            }
        }
        return null
    }
}
