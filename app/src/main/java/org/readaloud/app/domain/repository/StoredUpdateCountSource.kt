package org.readaloud.app.domain.repository

import kotlinx.coroutines.flow.Flow

interface StoredUpdateCountSource {
    fun storedCount(): Flow<Int>
}
