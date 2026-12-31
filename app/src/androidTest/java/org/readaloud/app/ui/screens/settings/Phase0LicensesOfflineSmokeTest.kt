// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.settings

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.ParcelFileDescriptor
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.BuildConfig
import org.readaloud.app.MainActivity
import org.readaloud.app.testing.FakeHolderResetRule
import org.readaloud.app.testing.NotificationPermissionRule
import org.readaloud.app.ui.theme.ReadAloudTheme

@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class Phase0LicensesOfflineSmokeTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val reset = FakeHolderResetRule()

    @get:Rule(order = 2)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val notificationPermission = NotificationPermissionRule()

    @Test
    fun offlineAccordionsExposeFullTextsAndAttributions() {
        val airplaneWasEnabled = shell("settings get global airplane_mode_on").trim() == "1"
        shell("cmd connectivity airplane-mode enable")
        try {
            assertEquals("1", shell("settings get global airplane_mode_on").trim())
            composeRule.onNodeWithTag("nav.settings").performClick()
            composeRule.onNodeWithTag("about.licenses").performScrollTo().performClick()
            composeRule.onNodeWithTag("licenses.screen").assertExists()
            composeRule.onNodeWithTag("nav.home").assertDoesNotExist()
            composeRule.onNodeWithTag("nav.search").assertDoesNotExist()
            composeRule.onNodeWithTag("nav.library").assertDoesNotExist()

            expandAndAssert(
                "licenses.agpl",
                "GNU AFFERO GENERAL PUBLIC LICENSE",
                "TERMS AND CONDITIONS",
            )
            expandAndAssert(
                "licenses.gpl",
                "GPL-3.0-or-later",
                "reader.js, formats.js, selection.js, find.js, marks.js",
                "GNU GENERAL PUBLIC LICENSE",
                "Nathan Poulson",
                "ADDITIONAL PERMISSION UNDER GNU GPL VERSION 3 SECTION 7",
                "extend this same additional permission",
            )
            expandAndAssert(
                "licenses.thirdParty",
                "BSD 3-Clause License",
                "Copyright (c) 2023, Gildas Lormeau",
                "Redistributions of source code must retain",
            )
            expandAndAssert("licenses.apache", "Apache License", "PDFium Authors")
            expandAndAssert("licenses.ofl", "SIL OPEN FONT LICENSE", "Reserved Font Name")
            composeRule.onNodeWithText("English audiobooks: librivox.org", substring = true)
                .assertDoesNotExist()
        } finally {
            shell("cmd connectivity airplane-mode ${if (airplaneWasEnabled) "enable" else "disable"}")
        }
    }

    @Test
    fun aboutSourceUsesExactReleaseArchiveAndLicensesRoute() {
        val recordingContext = RecordingContext(composeRule.activity)
        setIsolatedComposeContent(recordingContext) {
            val viewModel = hiltViewModel<SettingsViewModel>()
            ReadAloudTheme {
                SettingsScreen(onOpenSourcePriority = {}, viewModel = viewModel)
            }
        }

        composeRule.onNodeWithText("ReadAloud is an independent app", substring = true)
            .performScrollTo().assertExists()
        composeRule.onNodeWithTag("about.sourceCode").performScrollTo().performClick()
        composeRule.runOnIdle {
            assertEquals(1, recordingContext.intents.size)
            val intent = recordingContext.intents.single()
            val tag = "v${BuildConfig.VERSION_NAME}"
            assertEquals(Intent.ACTION_VIEW, intent.action)
            assertEquals(
                "https://github.com/musorai/ReadAloud/releases/download/$tag/readaloud-$tag-source.tar.gz",
                intent.dataString,
            )
            assertTrue(intent.hasExtra("android.support.customtabs.extra.SESSION"))
            assertTrue(intent.getBooleanExtra("android.support.customtabs.extra.ENABLE_URLBAR_HIDING", false))
        }
    }

    private fun expandAndAssert(group: String, vararg expected: String) {
        composeRule.onNodeWithTag("licenses.screen").performScrollToNode(hasTestTag(group))
        composeRule.onNodeWithTag(group).performClick()
        val body = composeRule.onNodeWithTag("$group.fullText").performScrollTo()
        expected.forEach { body.assertTextContains(it, substring = true) }
    }

    private fun setIsolatedComposeContent(context: Context, content: @Composable () -> Unit) {
        val composeView = findComposeView(composeRule.activity.window.decorView)
            ?: error("ComposeView not found on MainActivity")
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            composeView.setContent {
                CompositionLocalProvider(LocalContext provides context) { content() }
            }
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

    private fun shell(command: String): String = ParcelFileDescriptor.AutoCloseInputStream(
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command),
    ).bufferedReader().use { it.readText() }

    private class RecordingContext(base: Context) : ContextWrapper(base) {
        val intents = mutableListOf<Intent>()

        override fun startActivity(intent: Intent) {
            intents += Intent(intent)
        }
    }
}
