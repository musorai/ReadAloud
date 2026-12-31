// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.repository

import kotlinx.coroutines.flow.Flow
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.BrowseSort
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.ListeningCategory
import org.readaloud.app.domain.model.DownloadDestination
import org.readaloud.app.domain.model.NarrationPreference
import org.readaloud.app.domain.model.SourcePreference

interface SettingsRepository {
    val settings: Flow<AppSettings>

    suspend fun setEnabledSources(sources: List<String>)

    /**
     * Toggles ONE source's discovery enablement with a read-modify-write
     * inside ONE edit (plan F3.10, M29): quick toggles can no longer lose
     * each other's updates. Carries the collapse-to-default rule (design 4.1).
     */
    suspend fun setSourceEnabled(sourceName: String, enabled: Boolean)

    /** Adds/removes ONE skipped series inside a single edit (M29). */
    suspend fun addSkippedSeriesId(id: String)
    suspend fun removeSkippedSeriesId(id: String)

    /** Adds/removes ONE preferred language inside a single edit (M29). */
    suspend fun addPreferredLanguage(tag: String)
    suspend fun removePreferredLanguage(tag: String)
    suspend fun clearPreferredLanguages()

    /** Shows/hides ONE Home shelf inside a single edit (M29). */
    suspend fun setShelfHidden(typeName: String, visible: Boolean)

    /** Restores the shelf defaults: nothing hidden, inside a single edit. */
    suspend fun clearHiddenShelves()

    /**
     * Restores the DEFAULT Home arrangement in ONE edit (re-check MINOR-6):
     * nothing hidden and no custom order — the previous two separate edits
     * let readers see a half-restored shelf state.
     */
    suspend fun restoreShelfDefaults()

    /** Moves ONE shelf up/down inside a single edit (M29). */
    suspend fun moveShelf(typeName: String, up: Boolean)

    /** Moves either a listening category or one of its own providers in one edit. */
    suspend fun moveSourcePriority(category: ListeningCategory, source: BookSource?, by: Int)

    /** Mutes/unmutes ONE update type inside a single edit (M29). */
    suspend fun setUpdateTypeMuted(typeName: String, muted: Boolean)
    suspend fun setBrowseSort(sort: BrowseSort)
    suspend fun setPlaybackSpeed(speed: Float)
    suspend fun setSkipIntervalSeconds(seconds: Int)
    suspend fun setCacheLimitBytes(bytes: Long)
    suspend fun setAutoCleanup(enabled: Boolean)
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

    /** Adds/removes ONE dismissed recommendation inside a single edit (M29). */
    suspend fun addDismissedRecommendation(key: String)
    suspend fun removeDismissedRecommendation(key: String)
    suspend fun setEnrichmentEnabled(enabled: Boolean)

    /** Opt-in gate for YouTube -> ABS copies (default false). Default body keeps legacy test fakes source-compatible. */
    suspend fun setYoutubeCopyToServerEnabled(enabled: Boolean) = Unit
    suspend fun setExpansionDisclosureAccepted(accepted: Boolean)
    suspend fun setShelfOrder(types: List<String>)
    suspend fun setUpdateNotificationsEnabled(enabled: Boolean)
    suspend fun setMutedUpdateTypes(types: List<String>)
    suspend fun setUpdateDigest(digest: org.readaloud.app.domain.model.UpdateDigest)
    suspend fun setNarrationPreference(preference: NarrationPreference)

    // --- Discovery personalization (discovery design "Settings and migration").
    // Each setter is ONE edit, matching the M29 single-edit rule. ---

    /** Persists the selected canonical genre IDs ([DiscoveryGenres]). */
    suspend fun setDiscoveryInterestGenreIds(ids: List<String>)

    suspend fun saveDiscoveryInterests(ids: List<String>, favourites: List<org.readaloud.app.domain.model.DiscoveryFavourite>)

    /** Save OR explicit Skip completes the interests invitation (design 1). */
    suspend fun setDiscoveryInterestSetupDone(done: Boolean)

    /** Mixed mode: external-only titles may appear in For you (default off). */
    suspend fun setIncludeExternalInRecommendations(enabled: Boolean)

    /** The single external-search switch for submitted searches (default on). */
    suspend fun setSearchProvider(provider: org.readaloud.app.domain.model.ExternalProviderId, enabled: Boolean)

    suspend fun setSearchExternalServices(enabled: Boolean)

    /** Set only by an explicit search-scope choice (design settings table). */
    suspend fun setExternalSearchDisclosureSeen(seen: Boolean)

    /** Manual marketplace scope override; "AUTO" resolves from the device region. */
    suspend fun setDiscoveryStorefront(storefront: String)

    /**
     * Epoch ms of the last digest notification the worker delivered (H22),
     * or null when none was delivered yet. The digest worker skips a run
     * whose cadence period has not elapsed since this moment - WorkManager's
     * periodic clock alone is not trusted for the user-facing cadence.
     */
    suspend fun lastDigestAt(): Long?
    suspend fun setLastDigestAt(epochMs: Long)
}