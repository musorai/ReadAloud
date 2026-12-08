package org.readaloud.app.domain.repository

import kotlinx.coroutines.flow.Flow
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.BrowseSort
import org.readaloud.app.domain.model.DownloadDestination
import org.readaloud.app.domain.model.NarrationPreference
import org.readaloud.app.domain.model.SourcePreference

interface SettingsRepository {
    val settings: Flow<AppSettings>

    suspend fun setEnabledSources(sources: List<String>)
    suspend fun setBrowseSort(sort: BrowseSort)
    suspend fun setPlaybackSpeed(speed: Float)
    suspend fun setSkipIntervalSeconds(seconds: Int)
    suspend fun setCacheLimitBytes(bytes: Long)
    suspend fun setAutoCleanup(enabled: Boolean)
    suspend fun setAbsUrl(url: String)
    suspend fun setAbsLibraryId(id: String)
    suspend fun setAbsFolderId(id: String)
    suspend fun setAbsWifiOnly(enabled: Boolean)
    suspend fun setDownloadDestination(destination: DownloadDestination)
    suspend fun setRememberDownloadDestination(remember: Boolean)
    suspend fun setPreferredLanguages(languages: List<String>)
    suspend fun setSkippedSeriesIds(ids: List<String>)
    suspend fun setDismissedRecommendations(keys: List<String>)
    suspend fun setEnrichmentEnabled(enabled: Boolean)
    suspend fun setExpansionDisclosureAccepted(accepted: Boolean)
    suspend fun setShelfHidden(types: List<String>)
    suspend fun setShelfOrder(types: List<String>)
    suspend fun setUpdateNotificationsEnabled(enabled: Boolean)
    suspend fun setMutedUpdateTypes(types: List<String>)
    suspend fun setUpdateDigest(digest: org.readaloud.app.domain.model.UpdateDigest)
    suspend fun setNarrationPreference(preference: NarrationPreference)

    /**
     * Epoch ms of the last digest notification the worker delivered (H22),
     * or null when none was delivered yet. The digest worker skips a run
     * whose cadence period has not elapsed since this moment - WorkManager's
     * periodic clock alone is not trusted for the user-facing cadence.
     */
    suspend fun lastDigestAt(): Long?
    suspend fun setLastDigestAt(epochMs: Long)
}