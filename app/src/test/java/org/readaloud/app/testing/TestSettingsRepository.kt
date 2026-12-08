package org.readaloud.app.testing

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import org.readaloud.app.data.local.prefs.SettingsRepositoryImpl
import org.readaloud.app.domain.model.AppSettings

/**
 * A JVM [org.readaloud.app.domain.repository.SettingsRepository] over an
 * in-memory DataStore: reads decode like the real store (same keys), writes
 * mutate the same store, so repository tests exercise the real decode paths.
 * Mutable in place for tests that flip a setting mid-test.
 */
class TestSettingsRepository(settings: AppSettings = AppSettings()) :
    org.readaloud.app.domain.repository.SettingsRepository {

    private val store = SettingsRepositoryImpl(MutablePreferencesDataStore())

    init {
        // Seed by WRITING through the real impl, so the keys match exactly.
        kotlinx.coroutines.runBlocking {
            store.setPreferredLanguages(settings.preferredLanguages)
            store.setNarrationPreference(settings.narrationPreference)
            store.setEnrichmentEnabled(settings.enrichmentEnabled)
            store.setEnabledSources(settings.enabledSources)
            store.setBrowseSort(settings.browseSort)
        }
    }

    override val settings: Flow<AppSettings> = store.settings

    override suspend fun setEnabledSources(sources: List<String>) = store.setEnabledSources(sources)
    override suspend fun setBrowseSort(sort: org.readaloud.app.domain.model.BrowseSort) =
        store.setBrowseSort(sort)
    override suspend fun setPlaybackSpeed(speed: Float) = store.setPlaybackSpeed(speed)
    override suspend fun setSkipIntervalSeconds(seconds: Int) = store.setSkipIntervalSeconds(seconds)
    override suspend fun setCacheLimitBytes(bytes: Long) = store.setCacheLimitBytes(bytes)
    override suspend fun setAutoCleanup(enabled: Boolean) = store.setAutoCleanup(enabled)
    override suspend fun setAbsUrl(url: String) = store.setAbsUrl(url)
    override suspend fun setAbsLibraryId(id: String) = store.setAbsLibraryId(id)
    override suspend fun setAbsFolderId(id: String) = store.setAbsFolderId(id)
    override suspend fun setAbsWifiOnly(enabled: Boolean) = store.setAbsWifiOnly(enabled)
    override suspend fun setDownloadDestination(
        destination: org.readaloud.app.domain.model.DownloadDestination,
    ) = store.setDownloadDestination(destination)
    override suspend fun setRememberDownloadDestination(remember: Boolean) =
        store.setRememberDownloadDestination(remember)
    override suspend fun setPreferredLanguages(languages: List<String>) =
        store.setPreferredLanguages(languages)
    override suspend fun setSkippedSeriesIds(ids: List<String>) = store.setSkippedSeriesIds(ids)
    override suspend fun setDismissedRecommendations(keys: List<String>) =
        store.setDismissedRecommendations(keys)
    override suspend fun setEnrichmentEnabled(enabled: Boolean) =
        store.setEnrichmentEnabled(enabled)
    override suspend fun setExpansionDisclosureAccepted(accepted: Boolean) =
        store.setExpansionDisclosureAccepted(accepted)
    override suspend fun setShelfHidden(types: List<String>) = store.setShelfHidden(types)
    override suspend fun setShelfOrder(types: List<String>) = store.setShelfOrder(types)

    override suspend fun lastDigestAt(): Long? = store.lastDigestAt()

    override suspend fun setLastDigestAt(epochMs: Long) = store.setLastDigestAt(epochMs)
    override suspend fun setUpdateNotificationsEnabled(enabled: Boolean) =
        store.setUpdateNotificationsEnabled(enabled)
    override suspend fun setMutedUpdateTypes(types: List<String>) =
        store.setMutedUpdateTypes(types)
    override suspend fun setUpdateDigest(digest: org.readaloud.app.domain.model.UpdateDigest) =
        store.setUpdateDigest(digest)
    override suspend fun setNarrationPreference(
        preference: org.readaloud.app.domain.model.NarrationPreference,
    ) = store.setNarrationPreference(preference)

    suspend fun current(): AppSettings = settings.first()

    /** Mutable in-memory DataStore (the DiscoveryFederationTest pattern). */
    private class MutablePreferencesDataStore :
        androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences> {
        val state =
            MutableStateFlow<androidx.datastore.preferences.core.Preferences>(
                androidx.datastore.preferences.core.emptyPreferences(),
            )
        override val data: Flow<androidx.datastore.preferences.core.Preferences> = state
        override suspend fun updateData(
            block: suspend (androidx.datastore.preferences.core.Preferences) ->
                androidx.datastore.preferences.core.Preferences,
        ): androidx.datastore.preferences.core.Preferences {
            val next = block(state.value)
            state.value = next
            return next
        }
    }
}
