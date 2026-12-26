package org.readaloud.app.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.MainActivity
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.ui.screens.search.SearchTags

@HiltAndroidTest
@MediumTest
@RunWith(AndroidJUnit4::class)
class DiscoverSearchImeE2ETest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val cleanGraphRule = org.junit.rules.TestRule { base, _ ->
        object : org.junit.runners.model.Statement() {
            override fun evaluate() {
                FakeHolder.reset()
                base.evaluate()
            }
        }
    }

    @get:Rule(order = 2)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun setup() {
        hiltRule.inject()
        FakeHolder.reset()
    }

    private fun typeIncrementalPerCharacter(word: String) {
        val sb = StringBuilder()
        for (ch in word) {
            sb.append(ch)
            composeRule.onNodeWithTag(SearchTags.FIELD).performTextReplacement(sb.toString())
            composeRule.waitForIdle()
        }
    }

    private fun fieldText(): String =
        composeRule.onNodeWithTag(SearchTags.FIELD)
            .fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    private fun assertFieldGeometryUnchanged(initialWidthPx: Float, initialTopPx: Float, label: String) {
        val r = composeRule.onNodeWithTag(SearchTags.FIELD).fetchSemanticsNode().boundsInRoot
        val w = r.width
        val t = r.top
        assertTrue("$label: field width changed from $initialWidthPx to $w", kotlin.math.abs(w - initialWidthPx) <= 5.25f)
        assertTrue("$label: field top moved from $initialTopPx to $t", kotlin.math.abs(t - initialTopPx) <= 10.5f)
    }

    @Test
    fun incrementalCharacterInputKeepsFieldWideFocusedAndComplete() {
        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.waitUntil(timeoutMillis = 8_000) {
            composeRule.onAllNodesWithTag(SearchTags.FIELD).fetchSemanticsNodes().isNotEmpty()
        }
        val initialBounds = composeRule.onNodeWithTag(SearchTags.FIELD).fetchSemanticsNode().boundsInRoot
        val initialW = initialBounds.width
        val initialT = initialBounds.top

        composeRule.onNodeWithTag(SearchTags.FIELD).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            runCatching { composeRule.onNodeWithTag(SearchTags.FIELD).assertIsFocused(); true }.getOrDefault(false)
        }
        Thread.sleep(500)

        // First key: after this the broken layout swaps to a narrow top-bar field.
        val prefixes = listOf("c", "co", "cou", "coun", "count")
        for (prefix in prefixes) {
            composeRule.onNodeWithTag(SearchTags.FIELD).performTextReplacement(prefix)
            composeRule.waitForIdle()
            composeRule.onAllNodesWithTag(SearchTags.FIELD).assertCountEquals(1)
            assertFieldGeometryUnchanged(initialW, initialT, "after '$prefix'")
        }

        assertEquals("count", fieldText())
        composeRule.onNodeWithTag(SearchTags.FIELD).assertIsFocused()

        // Clear restores landing with readable wide field and empty text.
        composeRule.onNodeWithTag(SearchTags.CLOSE).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            fieldText().isEmpty()
        }
        assertFieldGeometryUnchanged(initialW, initialT, "after clear")
    }

    @Test
    fun topBarMatchesHomeAndLibraryGeometryAndDoesNotShiftOnTyping() {
        fun bounds(tag: String) = composeRule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot

        // Home is initial destination.
        composeRule.waitUntil(timeoutMillis = 8_000) {
            composeRule.onAllNodesWithTag("topBar.brand").fetchSemanticsNodes().isNotEmpty()
        }
        val homeRoot = bounds("topBar.root")
        val homeBrand = bounds("topBar.brand")

        composeRule.onNodeWithTag("nav.library").performClick()
        composeRule.waitForIdle()
        assertEquals(homeRoot.top, bounds("topBar.root").top, 1.0f)
        assertEquals(homeRoot.height, bounds("topBar.root").height, 1.0f)
        assertEquals(homeBrand.left, bounds("topBar.brand").left, 1.0f)
        assertEquals(homeBrand.width, bounds("topBar.brand").width, 1.0f)
        assertEquals(homeBrand.height, bounds("topBar.brand").height, 1.0f)

        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.waitUntil(timeoutMillis = 8_000) {
            composeRule.onAllNodesWithTag(SearchTags.FIELD).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(homeRoot.top, bounds("topBar.root").top, 1.0f)
        assertEquals(homeRoot.height, bounds("topBar.root").height, 1.0f)
        assertEquals(homeBrand.left, bounds("topBar.brand").left, 1.0f)
        assertEquals(homeBrand.width, bounds("topBar.brand").width, 1.0f)
        assertEquals(homeBrand.height, bounds("topBar.brand").height, 1.0f)

        composeRule.onNodeWithTag(SearchTags.FIELD).performClick()
        Thread.sleep(400)
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextReplacement("c")
        composeRule.waitForIdle()
        val resultRoot = bounds("topBar.root")
        val resultBrand = bounds("topBar.brand")
        assertEquals(homeRoot.top, resultRoot.top, 1.0f)
        assertEquals(homeRoot.height, resultRoot.height, 1.0f)
        assertEquals(homeBrand.left, resultBrand.left, 1.0f)
        assertEquals(homeBrand.width, resultBrand.width, 1.0f)
        assertEquals(homeBrand.height, resultBrand.height, 1.0f)
    }

    @Test
    fun magnifierFocusThenIncrementalCharacterInputWorks() {
        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.waitUntil(timeoutMillis = 8_000) {
            composeRule.onAllNodesWithTag(SearchTags.OPEN).fetchSemanticsNodes().isNotEmpty()
        }
        val initialBounds = composeRule.onNodeWithTag(SearchTags.FIELD).fetchSemanticsNode().boundsInRoot
        val initialW = initialBounds.width
        val initialT = initialBounds.top

        composeRule.onNodeWithTag(SearchTags.OPEN).performClick()
        Thread.sleep(600)
        typeIncrementalPerCharacter("dune")

        assertEquals("dune", fieldText())
        assertFieldGeometryUnchanged(initialW, initialT, "after magnifier focus typing")
    }
}
