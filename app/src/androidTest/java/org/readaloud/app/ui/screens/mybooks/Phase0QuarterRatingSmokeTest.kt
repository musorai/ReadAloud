// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.mybooks

import android.content.res.Configuration
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.util.Locale
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.MainActivity
import org.readaloud.app.data.imports.LibraryCsv
import org.readaloud.app.data.imports.LibraryImportRepository
import org.readaloud.app.data.imports.LibraryImportResult
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.FakeHolderResetRule
import org.readaloud.app.testing.NotificationPermissionRule
import org.readaloud.app.ui.theme.ReadAloudTheme

@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class Phase0QuarterRatingSmokeTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val reset = FakeHolderResetRule()

    @get:Rule(order = 2)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val notificationPermission = NotificationPermissionRule()

    private val locale = mutableStateOf(Locale.ENGLISH)
    private val selected = mutableStateOf<String?>(null)

    @Test
    fun quarterRatingsRenderWithoutTruncationAndFilterCorrectly() {
        seedRatings()
        showCollection()

        composeRule.onNodeWithText("Quarter").performClick()
        composeRule.onNodeWithTag("myBooks.detail.rating").performScrollTo().assertTextEquals("3.25")

        composeRule.runOnIdle { selected.value = null }
        composeRule.onNodeWithTag("myBooks.filter.stars").performClick()
        composeRule.onNodeWithText("3 stars").performClick()
        composeRule.onNodeWithText("Quarter").assertDoesNotExist()
        composeRule.onNodeWithText("Clear filters").performClick()
        composeRule.onNodeWithText("Quarter").assertExists()

        composeRule.onNodeWithTag("myBooks.filter.stars").performClick()
        composeRule.onNodeWithText("5 stars").performClick()
        composeRule.onNodeWithText("Whole").assertExists()
        composeRule.onNodeWithText("Quarter").assertDoesNotExist()
    }

    @Test
    fun nullAndWholeStarOverridesRenderInEnglishAndRussian() {
        val quarterKey = seedRatings()
        runBlocking { LibraryImportRepository(FakeHolder.database).setRating(quarterKey, 5) }
        showCollection()

        composeRule.onNodeWithText("Unrated").performClick()
        composeRule.onNodeWithTag("myBooks.detail.rating").performScrollTo().assertTextEquals("No rating")
        composeRule.runOnIdle { locale.value = Locale.forLanguageTag("ru") }
        composeRule.onNodeWithTag("myBooks.detail.rating").assertTextEquals("Без оценки")

        composeRule.runOnIdle { selected.value = null }
        composeRule.onNodeWithText("Quarter").performClick()
        composeRule.onNodeWithTag("myBooks.detail.rating").performScrollTo().assertTextEquals("5 звёзд")
        composeRule.runOnIdle { locale.value = Locale.ENGLISH }
        composeRule.onNodeWithTag("myBooks.detail.rating").performClick()
        composeRule.onNodeWithText("Use imported value").performScrollTo().performClick()
        composeRule.onNodeWithTag("myBooks.detail.rating").assertTextEquals("3.25")
        composeRule.runOnIdle { locale.value = Locale.forLanguageTag("ru") }
        composeRule.onNodeWithTag("myBooks.detail.rating").assertTextEquals("3,25")
        composeRule.runOnIdle { locale.value = Locale.ENGLISH }
        composeRule.onNodeWithTag("myBooks.detail.rating").assertTextEquals("3.25")
    }

    private fun seedRatings() = runBlocking {
        val repository = LibraryImportRepository(FakeHolder.database)
        val file = LibraryCsv.parse(
            "title,author,id,rating\nQuarter,A,quarter,3.25\nWhole,A,whole,5\nUnrated,A,unrated,0".byteInputStream(),
        )
        check(repository.commit(file, file.defaultMapping, repository.preview(file, file.defaultMapping)) is LibraryImportResult.Saved)
        return@runBlocking repository.holdings.first().single { it.book.title == "Quarter" }.key
    }

    private fun showCollection() = setIsolatedComposeContent {
        val viewModel = hiltViewModel<MyBooksViewModel>()
        val context = LocalContext.current
        val baseConfiguration = LocalConfiguration.current
        val configuration = remember(locale.value, baseConfiguration) {
            Configuration(baseConfiguration).apply {
                setLocale(this@Phase0QuarterRatingSmokeTest.locale.value)
                setLayoutDirection(this@Phase0QuarterRatingSmokeTest.locale.value)
            }
        }
        val localizedContext = remember(configuration) { context.createConfigurationContext(configuration) }
        CompositionLocalProvider(
            LocalContext provides localizedContext,
            LocalConfiguration provides configuration,
        ) {
            ReadAloudTheme {
                selected.value?.let { id ->
                    LibraryHoldingScreen(id, onRecording = {}, viewModel = viewModel)
                } ?: MyBooksScreen(
                    onListenAgain = {}, onImport = {}, onBook = { selected.value = it },
                    onManageSources = {}, onBackup = {}, viewModel = viewModel,
                )
            }
        }
    }

    private fun setIsolatedComposeContent(content: @Composable () -> Unit) {
        val composeView = findComposeView(composeRule.activity.window.decorView)
            ?: error("ComposeView not found on MainActivity")
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            composeView.setContent { content() }
        }
        composeRule.waitForIdle()
    }

    private fun findComposeView(view: View?): ComposeView? {
        if (view == null) return null
        if (view is ComposeView) return view
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                return findComposeView(view.getChildAt(index)) ?: continue
            }
        }
        return null
    }
}
