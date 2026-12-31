// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.db.entity

import androidx.room.Entity

/**
 * One retained public-provider observation with its own expiry (discovery
 * design section 8). Account-dependent access is NEVER written here — the
 * store holds public catalogue observations only.
 *
 * Partitions:
 * - LISTING: verified public catalogue observations by provider/market/entity.
 * - RATING: attributed rating snapshots.
 * - CHART: chart snapshots by list/market/period.
 * - NO_MATCH: confirmed external no-match results by normalized submitted
 *   query (15-minute TTL).
 * - AMBIGUOUS: unlinked/ambiguous identity outcomes per [matcherVersion]
 *   (seven-day TTL; a version bump invalidates immediately).
 *
 * Timeouts and failures are never negative-cached — they never become rows.
 */
@Entity(
    tableName = "provider_observations",
    primaryKeys = ["providerId", "market", "entityKind", "entityId"],
)
data class ProviderObservationEntity(
    val providerId: String,
    val market: String,
    val entityKind: String,
    val entityId: String,
    val payloadJson: String,
    val observedAt: Long,
    val expiresAt: Long,
    val matcherVersion: String?,
)
