package org.readaloud.app.testing

import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onNodeWithTag

/**
 * Waits for a tagged node to appear. Use instead of assertExists() for content
 * that loads asynchronously (ViewModel coroutines, service connections).
 * Uses the public assert APIs inside runCatching since fetchSemanticsNodes is
 * internal in current Compose versions.
 */
fun ComposeContentTestRule.awaitTag(tag: String, timeoutMs: Long = 5_000) {
    waitUntil(timeoutMillis = timeoutMs) {
        runCatching { onNodeWithTag(tag).assertExists() }.isSuccess
    }
}

/** Waits for a tagged node to disappear (state transitions out of loading/error). */
fun ComposeContentTestRule.awaitTagGone(tag: String, timeoutMs: Long = 5_000) {
    waitUntil(timeoutMillis = timeoutMs) {
        runCatching { onNodeWithTag(tag).assertDoesNotExist() }.isSuccess
    }
}