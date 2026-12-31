// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.repository

import org.readaloud.app.domain.model.UpdateEvent

interface FollowCoverSource {
    suspend fun coverUrlsFor(events: List<UpdateEvent>): Map<String, String?>
}
