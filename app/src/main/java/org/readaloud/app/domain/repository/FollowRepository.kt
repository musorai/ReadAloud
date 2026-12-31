// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.repository

import kotlinx.coroutines.flow.Flow
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.Follow
import org.readaloud.app.domain.model.FollowEntityType

/**
 * Explicit follow state for authors, series, narrators, and genres (product doc
 * section 4.3). Kept separate from bookmarks, inferred affinity, and playback
 * progress; unfollowing deletes no books, history, or downloads. Identity is
 * provider-scoped (source + externalId) so same-name entities never falsely merge.
 */
interface FollowRepository {
    fun observeFollows(): Flow<List<Follow>>
    fun observeFollows(type: FollowEntityType): Flow<List<Follow>>
    suspend fun isFollowing(type: FollowEntityType, source: BookSource, externalId: String): Boolean
    suspend fun follow(type: FollowEntityType, source: BookSource, externalId: String, displayName: String)
    suspend fun unfollow(type: FollowEntityType, source: BookSource, externalId: String)

    /**
     * Persists (or clears) the cross-provider series partner (K3): the
     * matcher-verified counterpart identity. Null clears it.
     */
    suspend fun setPartner(
        type: FollowEntityType,
        source: BookSource,
        externalId: String,
        partner: org.readaloud.app.domain.model.SeriesPartner?,
    )
}