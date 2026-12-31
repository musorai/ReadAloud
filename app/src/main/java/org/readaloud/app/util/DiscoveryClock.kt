// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.util

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Injectable wall clock for discovery cache/retention logic (discovery design
 * section 8). Production uses the system clock; tests inject a controlled
 * clock so TTL behaviour (15-min no-match, 7-day ambiguous, 24-h listings,
 * 6-h prices) is deterministic without sleeps.
 */
fun interface DiscoveryClock {
    fun nowEpochMs(): Long
}

@Singleton
class SystemDiscoveryClock @Inject constructor() : DiscoveryClock {
    override fun nowEpochMs(): Long = System.currentTimeMillis()
}
