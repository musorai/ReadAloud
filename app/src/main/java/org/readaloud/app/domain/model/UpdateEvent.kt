// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

/**
 * One consolidated update in the Your Updates feed (plan Task 15.3). The
 * reason is always grounded: a follow the listener made (author, genre,
 * narrator, series), matched provider-scoped. Ids are deterministic
 * ("SOURCE:bookId:REASON_TYPE"), so rescans never duplicate events or reset
 * seen/dismissed state.
 */
data class UpdateEvent(
    val id: String,
    val bookSource: BookSource,
    val bookId: String,
    val title: String,
    val author: String?,
    val reasonType: FollowEntityType,
    val reasonLabel: String,
    val createdAt: Long,
    val seen: Boolean,
    val dismissed: Boolean,
)