// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.repository

/**
 * The public-observation cache (discovery design section 8): verified public
 * catalogue observations by provider, market, entity and observation time.
 * Account-dependent access is never written here. Timeouts and failures are
 * never negative-cached — they never produce a row.
 */
enum class ObservationKind { LISTING, RATING, CHART, NO_MATCH, AMBIGUOUS }

data class ProviderObservation(
    val providerId: String,
    val market: String,
    val kind: ObservationKind,
    val entityId: String,
    val payloadJson: String,
    val observedAtEpochMs: Long,
    val expiresAtEpochMs: Long,
    val matcherVersion: String? = null,
)

interface ProviderObservationRepository {

    /**
     * Stores one observation; expiry derives from [ObservationKind] and the
     * repository clock (15-min no-match, 7-day ambiguous, 24-h listings and
     * charts). Caller-supplied shorter expiries are honoured via [ttlMs].
     */
    suspend fun put(
        providerId: String,
        market: String,
        kind: ObservationKind,
        entityId: String,
        payloadJson: String,
        matcherVersion: String? = null,
        ttlMs: Long? = null,
    )

    /** The row only when it is still fresh (and, for AMBIGUOUS, version-current). */
    suspend fun fresh(
        providerId: String,
        market: String,
        kind: ObservationKind,
        entityId: String,
    ): ProviderObservation?

    /** Every fresh row in one partition (e.g. a provider's chart snapshots). */
    suspend fun freshPartition(
        providerId: String,
        market: String,
        kind: ObservationKind,
    ): List<ProviderObservation>

    /** Drops expired rows and AMBIGUOUS rows from superseded matcher versions. */
    suspend fun purgeExpired(currentMatcherVersion: String)
}
