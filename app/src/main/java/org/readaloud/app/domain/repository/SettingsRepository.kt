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

    /**
     * Persists the Audiobookshelf library choice AND its upload folder in ONE
     * edit (plan F3.4/F3.10, findings H8, M29): readers never see a library
     * with a folder from the previous selection.
     */
    suspend fun setAbsLibrarySelection(libraryId: String, folderId: String)

    /**
     * Clears everything the Audiobookshelf connection owns in the settings
     * store, in ONE edit (plan F3.9/F3.10): URL, library, folder, and the
     * remembered download destination (back to "ask every time").
     */
    suspend fun clearAbsConnection()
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
}