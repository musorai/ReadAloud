package org.readaloud.app.testing

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.BrowseSort
import org.readaloud.app.domain.model.DownloadDestination
import org.readaloud.app.domain.model.NarrationPreference
import org.readaloud.app.domain.repository.SettingsRepository

/**
 * JVM-unit-test settings fake (state-based, no DataStore). Distinct from the
 * androidTest FakeSettingsRepository, which lives in the device source set.
 */
class TestSettingsRepository(initial: AppSettings = AppSettings()) : SettingsRepository {
    val state = MutableStateFlow(initial)

    override val settings: Flow<AppSettings> = state.map { it }

    override suspend fun setEnabledSources(sources: List<String>) {
        state.update { it.copy(enabledSources = sources) }
    }

    override suspend fun setBrowseSort(sort: BrowseSort) {
        state.update { it.copy(browseSort = sort) }
    }

    override suspend fun setPlaybackSpeed(speed: Float) {
        state.update { it.copy(playbackSpeed = speed) }
    }

    override suspend fun setSkipIntervalSeconds(seconds: Int) {
        state.update { it.copy(skipIntervalSeconds = seconds) }
    }

    override suspend fun setCacheLimitBytes(bytes: Long) {
        state.update { it.copy(cacheLimitBytes = bytes) }
    }

    override suspend fun setAutoCleanup(enabled: Boolean) {
        state.update { it.copy(autoCleanup = enabled) }
    }

    override suspend fun setAbsUrl(url: String) {
        state.update { it.copy(absUrl = url) }
    }

    override suspend fun setAbsLibraryId(id: String) {
        state.update { it.copy(absLibraryId = id) }
    }

    override suspend fun setAbsFolderId(id: String) {
        state.update { it.copy(absFolderId = id) }
    }

    override suspend fun setAbsLibrarySelection(libraryId: String, folderId: String) {
        state.update { it.copy(absLibraryId = libraryId, absFolderId = folderId) }
    }

    override suspend fun clearAbsConnection() {
        state.update {
            it.copy(
                absUrl = "",
                absLibraryId = "",
                absFolderId = "",
                downloadDestination = DownloadDestination.ASK,
                rememberDownloadDestination = false,
            )
        }
    }

    override suspend fun setAbsWifiOnly(enabled: Boolean) {
        state.update { it.copy(absWifiOnly = enabled) }
    }

    override suspend fun setDownloadDestination(destination: DownloadDestination) {
        state.update { it.copy(downloadDestination = destination) }
    }

    override suspend fun setRememberDownloadDestination(remember: Boolean) {
        state.update { it.copy(rememberDownloadDestination = remember) }
    }

    override suspend fun setPreferredLanguages(languages: List<String>) {
        state.update { it.copy(preferredLanguages = languages) }
    }

    override suspend fun setNarrationPreference(preference: NarrationPreference) {
        state.update { it.copy(narrationPreference = preference) }
    }

    override suspend fun setSkippedSeriesIds(ids: List<String>) {
        state.update { it.copy(skippedSeriesIds = ids) }
    }

    override suspend fun setDismissedRecommendations(keys: List<String>) {
        state.update { it.copy(dismissedRecommendations = keys) }
    }

    override suspend fun setEnrichmentEnabled(enabled: Boolean) {
        state.update { it.copy(enrichmentEnabled = enabled) }
    }

    override suspend fun setExpansionDisclosureAccepted(accepted: Boolean) {
        state.update { it.copy(expansionDisclosureAccepted = accepted) }
    }

    override suspend fun setShelfHidden(types: List<String>) {
        state.update { it.copy(hiddenShelves = types) }
    }

    override suspend fun setShelfOrder(types: List<String>) {
        state.update { it.copy(shelfOrder = types) }
    }

    override suspend fun setUpdateNotificationsEnabled(enabled: Boolean) {
        state.update { it.copy(updateNotificationsEnabled = enabled) }
    }

    override suspend fun setMutedUpdateTypes(types: List<String>) {
        state.update { it.copy(mutedUpdateTypes = types) }
    }

    override suspend fun setUpdateDigest(digest: org.readaloud.app.domain.model.UpdateDigest) {
        state.update { it.copy(updateDigest = digest) }
    }
}
