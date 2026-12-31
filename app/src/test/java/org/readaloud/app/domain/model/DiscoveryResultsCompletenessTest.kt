// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The shared completeness verdict for a federated search (review remediation
 * F8.7 review round, major 3): the bounded tracked-work recheck's
 * `last_checked_at` and the work page's availability claim must agree on
 * what counts as a COMPLETE check.
 */
class DiscoveryResultsCompletenessTest {

    private fun result(
        vararg statuses: SourceStatus,
        partialPages: Boolean = false,
    ) = DiscoveryResults(
        outcomes = statuses.map { SourceOutcome(BookSource.LIBRIVOX, it) },
        partialPages = partialPages,
    )

    @Test
    fun anAllOkFanOutIsComplete() {
        assertTrue(result(SourceStatus.OK, SourceStatus.OK).isCompleteCheck())
    }

    @Test
    fun aFailedOutcomeIsIncomplete() {
        assertFalse(result(SourceStatus.OK, SourceStatus.FAILED).isCompleteCheck())
    }

    @Test
    fun aTimedOutOutcomeIsIncomplete() {
        assertFalse(result(SourceStatus.OK, SourceStatus.TIMED_OUT).isCompleteCheck())
    }

    @Test
    fun anOfflineOutcomeIsIncomplete() {
        assertFalse(result(SourceStatus.OFFLINE).isCompleteCheck())
    }

    @Test
    fun anEmptyFanOutIsIncomplete() {
        // No outcomes: the query never ran (e.g. zero enabled sources).
        assertFalse(result().isCompleteCheck())
    }

    @Test
    fun aPartialPageIsIncomplete() {
        assertFalse(
            result(SourceStatus.OK, partialPages = true).isCompleteCheck(),
        )
    }

    @Test
    fun unsupportedAloneDoesNotBreakCompleteness() {
        // UNSUPPORTED is a scoped-empty verdict, not a failed fetch: the
        // healthy sources' answers stand.
        assertTrue(result(SourceStatus.OK, SourceStatus.UNSUPPORTED).isCompleteCheck())
    }
}
