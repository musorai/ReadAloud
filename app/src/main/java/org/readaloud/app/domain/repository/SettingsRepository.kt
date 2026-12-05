package org.readaloud.app.domain.repository

import kotlinx.coroutines.flow.Flow
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.BrowseSort
import org.readaloud.app.domain.model.SourcePreference

interface SettingsRepository {
    val settings: Flow<AppSettings>

    suspend fun setPreferredSource(preference: SourcePreference)
    suspend fun setBrowseSort(sort: BrowseSort)
    suspend fun setPlaybackSpeed(speed: Float)
    suspend fun setSkipIntervalSeconds(seconds: Int)
    suspend fun setCacheLimitBytes(bytes: Long)
    suspend fun setAutoCleanup(enabled: Boolean)
}