// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.repository

import kotlinx.coroutines.flow.Flow
import org.readaloud.app.domain.model.UpdateEvent

/**
 * The consolidated updates feed (plan Task 15.3). Events are deterministic
 * and idempotent: rescans never duplicate one or reset its seen/dismissed
 * state. Dismissing removes the event from the feed; it never touches books,
 * follows, or playback history.
 */
interface UpdateRepository {
    fun observeEvents(): Flow<List<UpdateEvent>>
    fun observeUnseenCount(): Flow<Int>
    suspend fun get(id: String): UpdateEvent?

    /** Records an event only when absent; returns true when newly created. */
    suspend fun recordIfAbsent(event: UpdateEvent): Boolean
    suspend fun markSeen(id: String)
    suspend fun markAllSeen()
    suspend fun dismiss(id: String)
}