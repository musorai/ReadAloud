// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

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

    override suspend fun setYoutubeCopyToServerEnabled(enabled: Boolean) {
        state.update { it.copy(youtubeCopyToServerEnabled = enabled) }
    }

    override suspend fun setEnabledSources(sources: List<String>) {
        state.update { it.copy(enabledSources = sources) }
    }

    override suspend fun setSourceEnabled(sourceName: String, enabled: Boolean) {
        state.update { settings ->
            // Mirror the REAL repository (M29, re-check MINOR-5): the toggle
            // modifies the EFFECTIVE source list and carries the collapse
            // rule; everything else - including the final provider switched
            // off - persists EXPLICIT (D02 policy).
            val current = org.readaloud.app.domain.model.DiscoveryScope
                .selectedSourceNames(settings).toMutableList()
            if (enabled) {
                if (sourceName !in current) current.add(sourceName)
            } else {
                current.remove(sourceName)
            }
            val collapsesToDefault =
                current.toSet() == org.readaloud.app.domain.model.DiscoveryScope
                    .defaultEnabledNames(settings) &&
                    current.none { it in org.readaloud.app.domain.model.DiscoveryScope.optInNames }
            if (collapsesToDefault) {
                settings.copy(
                    enabledSources = emptyList(),
                    discoverySourceMode = org.readaloud.app.domain.model.DiscoverySourceMode.DEFAULT,
                )
            } else {
                settings.copy(
                    enabledSources = current,
                    discoverySourceMode = org.readaloud.app.domain.model.DiscoverySourceMode.EXPLICIT,
                )
            }
        }
    }

    override suspend fun addSkippedSeriesId(id: String) {
        state.update { if (id !in it.skippedSeriesIds) it.copy(skippedSeriesIds = it.skippedSeriesIds + id) else it }
    }

    override suspend fun removeSkippedSeriesId(id: String) {
        state.update { it.copy(skippedSeriesIds = it.skippedSeriesIds - id) }
    }

    override suspend fun addPreferredLanguage(tag: String) {
        state.update { if (tag !in it.preferredLanguages) it.copy(preferredLanguages = it.preferredLanguages + tag) else it }
    }

    override suspend fun removePreferredLanguage(tag: String) {
        state.update { it.copy(preferredLanguages = it.preferredLanguages - tag) }
    }

    override suspend fun clearPreferredLanguages() {
        state.update { it.copy(preferredLanguages = emptyList()) }
    }

    override suspend fun clearHiddenShelves() {
        state.update { it.copy(hiddenShelves = emptyList()) }
    }

    /** Shelf defaults in ONE edit (re-check MINOR-6): nothing hidden, no custom order. */
    override suspend fun restoreShelfDefaults() {
        state.update { it.copy(hiddenShelves = emptyList(), shelfOrder = emptyList()) }
    }

    override suspend fun setShelfHidden(typeName: String, visible: Boolean) {
        state.update { settings ->
            val hidden = settings.hiddenShelves.toMutableList()
            if (visible) hidden.remove(typeName) else if (typeName !in hidden) hidden.add(typeName)
            settings.copy(hiddenShelves = hidden)
        }
    }

    override suspend fun moveSourcePriority(
        category: org.readaloud.app.domain.model.ListeningCategory,
        source: org.readaloud.app.domain.model.BookSource?,
        by: Int,
    ) {
        state.update { it.copy(sourcePriority = it.sourcePriority.move(category, source, by)) }
    }

    override suspend fun moveShelf(typeName: String, up: Boolean) {
        state.update { settings ->
            val current = settings.shelfOrder
                .ifEmpty { org.readaloud.app.domain.model.DEFAULT_SHELF_ORDER.map { it.name } }
                .toMutableList()
            val index = current.indexOf(typeName)
            if (index < 0) return@update settings
            val target = if (up) index - 1 else index + 1
            if (target !in current.indices) return@update settings
            current.removeAt(index)
            current.add(target, typeName)
            settings.copy(shelfOrder = current)
        }
    }

    override suspend fun setUpdateTypeMuted(typeName: String, muted: Boolean) {
        state.update { settings ->
            val mutedList = settings.mutedUpdateTypes.toMutableList()
            if (muted) {
                if (typeName !in mutedList) mutedList.add(typeName)
            } else {
                mutedList.remove(typeName)
            }
            settings.copy(mutedUpdateTypes = mutedList)
        }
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

    override suspend fun setDiscoveryInterestGenreIds(ids: List<String>) {
        state.update { it.copy(discoveryInterestGenreIds = ids) }
    }

    override suspend fun saveDiscoveryInterests(ids: List<String>, favourites: List<org.readaloud.app.domain.model.DiscoveryFavourite>) {
        state.value = state.value.copy(
            discoveryInterestGenreIds = ids, discoveryFavourites = favourites, discoveryInterestSetupDone = true,
        )
    }

    override suspend fun setDiscoveryInterestSetupDone(done: Boolean) {
        state.update { it.copy(discoveryInterestSetupDone = done) }
    }

    override suspend fun setIncludeExternalInRecommendations(enabled: Boolean) {
        state.update { it.copy(includeExternalInRecommendations = enabled) }
    }

    override suspend fun setSearchProvider(provider: org.readaloud.app.domain.model.ExternalProviderId, enabled: Boolean) {
        state.update { it.copy(searchProviders = if (enabled) it.searchProviders + provider else it.searchProviders - provider) }
    }

    override suspend fun setSearchExternalServices(enabled: Boolean) {
        state.update { it.copy(searchExternalServices = enabled) }
    }

    override suspend fun setExternalSearchDisclosureSeen(seen: Boolean) {
        state.update { it.copy(externalSearchDisclosureSeen = seen) }
    }

    override suspend fun setDiscoveryStorefront(storefront: String) {
        state.update { it.copy(discoveryStorefront = storefront) }
    }

    override suspend fun setSkippedSeriesIds(ids: List<String>) {
        state.update { it.copy(skippedSeriesIds = ids) }
    }

    override suspend fun addDismissedRecommendation(key: String) {
        state.update { if (key !in it.dismissedRecommendations) it.copy(dismissedRecommendations = it.dismissedRecommendations + key) else it }
    }

    override suspend fun removeDismissedRecommendation(key: String) {
        state.update { it.copy(dismissedRecommendations = it.dismissedRecommendations - key) }
    }

    override suspend fun setEnrichmentEnabled(enabled: Boolean) {
        state.update { it.copy(enrichmentEnabled = enabled) }
    }

    override suspend fun setExpansionDisclosureAccepted(accepted: Boolean) {
        state.update { it.copy(expansionDisclosureAccepted = accepted) }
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

    /** Digest worker marker (H22); plain field, nothing in the JVM tests reads it yet. */
    var lastDigestAt: Long? = null

    override suspend fun lastDigestAt(): Long? = lastDigestAt

    override suspend fun setLastDigestAt(epochMs: Long) {
        lastDigestAt = epochMs
    }
}
