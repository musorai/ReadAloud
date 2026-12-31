// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.download

import javax.inject.Inject
import javax.inject.Singleton

/**
 * The copy worker's backoff timings (F4.8). Injected, so the instrumented
 * tests run the bounded scan/chapters-post loops with test-sized delays
 * instead of real-time seconds.
 */
@Singleton
class CopyBackoff @Inject constructor() {
    /** The bounded scan/chapters-poll attempts after an upload. */
    var scanAttempts: Int = 5
    var scanBaseMs: Long = 1_000L

    /** The bounded backoff attempts of the D3 chapters post (500 until the scan). */
    var chaptersAttempts: Int = 5
    var chaptersBaseMs: Long = 2_000L
}
