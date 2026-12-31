// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.repository

import org.readaloud.app.domain.model.DiscoveryQuery
import org.readaloud.app.domain.model.DiscoveryResults
import org.readaloud.app.domain.model.ExpandedDiscoveryResults

/**
 * Expanded discovery (unified catalogue design 5.4): an explicitly requested
 * bibliographic search for works with no known available recording. The call
 * is the per-query consent: nothing here runs automatically.
 */
interface ExpandedDiscoveryRepository {

    /**
     * Runs the expanded query. [available] carries the same query's successful
     * recording results: verified title matches belong with their recordings
     * (never a second metadata-only card), and their outcome decides whether
     * an unmatched work is "none in your sources" or "check incomplete".
     *
     * Privacy (design 5.4): a personal-only or provider-restricted scope is
     * NOT sent externally unless [confirmedPrivateScope] is true - the caller
     * must have obtained an explicit scope expansion from the user first.
     */
    suspend fun expand(
        query: DiscoveryQuery,
        available: DiscoveryResults,
        confirmedPrivateScope: Boolean = false,
    ): ExpandedDiscoveryResults
}