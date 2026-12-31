// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.testing

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToKey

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

/** Home composes only visible shelves. Wait for the key, then bring the lane into view. */
fun ComposeContentTestRule.scrollToHomeShelf(key: String, timeoutMs: Long = 5_000) {
    waitUntil(timeoutMillis = timeoutMs) {
        runCatching { onNodeWithTag("home.shelves").performScrollToKey(key) }.isSuccess
    }
}

/** A missing node alone cannot distinguish an absent shelf from one outside the viewport. */
fun ComposeContentTestRule.hasHomeShelf(key: String): Boolean =
    onNodeWithTag("home.shelves").fetchSemanticsNode().config[SemanticsProperties.IndexForKey](key) >= 0
