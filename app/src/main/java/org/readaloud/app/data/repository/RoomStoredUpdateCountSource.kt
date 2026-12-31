// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import org.readaloud.app.data.local.db.dao.UpdateEventDao
import org.readaloud.app.domain.repository.StoredUpdateCountSource

@Singleton
class RoomStoredUpdateCountSource @Inject constructor(
    private val updateEventDao: UpdateEventDao,
) : StoredUpdateCountSource {
    override fun storedCount(): Flow<Int> = updateEventDao.observeTotalCount()
}
