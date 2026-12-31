// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.discovery

import org.readaloud.app.domain.model.Follow
import org.readaloud.app.domain.model.UpdateEvent

enum class FollowModuleMode { COLD_CARD, ROWS, HIDDEN }

data class FollowModuleState(
    val mode: FollowModuleMode,
    val rows: List<UpdateEvent> = emptyList(),
    val covers: Map<String, String?> = emptyMap(),
)

fun selectFollowUpdates(
    events: List<UpdateEvent>,
    follows: List<Follow>,
    hasAnyStoredUpdates: Boolean,
    covers: Map<String, String?> = emptyMap(),
    limit: Int = 3,
): FollowModuleState {
    val active = events
        .filter { !it.dismissed }
        .sortedWith(compareByDescending<UpdateEvent> { it.createdAt }.thenBy { it.id })
    if (active.isNotEmpty()) {
        val rows = active.take(limit)
        val rowKeys = rows.map { "${it.bookSource.name}:${it.bookId}" }.toSet()
        return FollowModuleState(
            mode = FollowModuleMode.ROWS,
            rows = rows,
            covers = covers.filterKeys { it in rowKeys },
        )
    }
    return FollowModuleState(
        mode = if (!hasAnyStoredUpdates && follows.isEmpty()) {
            FollowModuleMode.COLD_CARD
        } else {
            FollowModuleMode.HIDDEN
        },
    )
}
