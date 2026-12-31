// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.prefs

import androidx.datastore.core.DataStore
import kotlinx.serialization.json.Json
import org.readaloud.app.domain.model.DiscoveryFavourite
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.BrowseSort
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.ListeningCategory
import org.readaloud.app.domain.model.SourcePriority
import org.readaloud.app.domain.model.DiscoveryScope
import org.readaloud.app.domain.model.DiscoverySourceMode
import org.readaloud.app.domain.model.DownloadDestination
import org.readaloud.app.domain.model.NarrationPreference
import org.readaloud.app.domain.model.PopularShelfMigration
import org.readaloud.app.domain.model.SourcePreference
import org.readaloud.app.domain.repository.SettingsRepository
import org.readaloud.app.util.catching
import javax.inject.Inject

private val KEY_SLEEP_REWIND_SECONDS = intPreferencesKey("sleep_rewind_seconds")
private val KEY_AUTO_SLEEP_ENABLED = booleanPreferencesKey("auto_sleep_enabled")
private val KEY_AUTO_SLEEP_START = intPreferencesKey("auto_sleep_start_minutes")
private val KEY_AUTO_SLEEP_END = intPreferencesKey("auto_sleep_end_minutes")
private val KEY_SHAKE_MODE = stringPreferencesKey("shake_mode")
private val KEY_SHAKE_SENSITIVITY = stringPreferencesKey("shake_sensitivity")
private val KEY_DEFAULT_PITCH = intPreferencesKey("default_playback_pitch_semitones")
private val KEY_PITCH_BY_BOOK = stringPreferencesKey("playback_pitch_by_book")
private val KEY_SKIP_SILENCE = booleanPreferencesKey("skip_silence_enabled")
private val KEY_INTERRUPTED_FADE = floatPreferencesKey("active_interrupted_fade_volume")

private fun Preferences.pitchByBook(): Map<String, Int> = this[KEY_PITCH_BY_BOOK]?.let { encoded ->
    catching { Json.decodeFromString<Map<String, Int>>(encoded) }.getOrNull()
}.orEmpty().mapValues { (_, pitch) -> pitch.coerceIn(-6, 6) }

/** D12 writes stay in DataStore; active timer state is never mistaken for a preference. */
class D12PlaybackSettingsStore @Inject constructor(private val dataStore: DataStore<Preferences>) {
    suspend fun setPitchForBook(bookKey: String, semitones: Int) {
        dataStore.edit { prefs ->
            prefs[KEY_PITCH_BY_BOOK] = Json.encodeToString(
                prefs.pitchByBook() + (bookKey to semitones.coerceIn(-6, 6)),
            )
        }
    }

    suspend fun pitchForBook(bookKey: String, default: Int): Int =
        dataStore.data.first().pitchByBook()[bookKey] ?: default.coerceIn(-6, 6)

    suspend fun setSkipSilence(enabled: Boolean) {
        dataStore.edit { it[KEY_SKIP_SILENCE] = enabled }
    }

    suspend fun skipSilence(default: Boolean): Boolean = dataStore.data.first()[KEY_SKIP_SILENCE] ?: default

    suspend fun setShakeMode(mode: String) {
        dataStore.edit { it[KEY_SHAKE_MODE] = mode }
    }

    suspend fun saveInterruptedFade(volume: Float?) {
        dataStore.edit { prefs ->
            if (volume == null) prefs.remove(KEY_INTERRUPTED_FADE) else prefs[KEY_INTERRUPTED_FADE] = volume
        }
    }

    suspend fun interruptedFadeVolume(): Float? = dataStore.data.first()[KEY_INTERRUPTED_FADE]
}

internal data class StoredSourceSelection(
    val sourceNames: List<String>,
    val unknownOnly: Boolean,
)

internal fun decodeStoredSourceSelection(value: String?): StoredSourceSelection {
    val tokens = value.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }
    val sourceNames = tokens.mapNotNull { BookSource.fromStoredOrNull(it)?.name }
    return StoredSourceSelection(
        sourceNames = sourceNames,
        // An unknown-only allowlist is an explicit all-off selection, never an
        // empty DEFAULT list that would silently enable every public source.
        unknownOnly = tokens.isNotEmpty() && sourceNames.isEmpty(),
    )
}

class SettingsRepositoryImpl(private val dataStore: DataStore<Preferences>) : SettingsRepository {

    override val settings: Flow<AppSettings> = dataStore.data
        // M31: a read failure (file replaced under us and similar) degrades to
        // defaults; the factory-level corruption handler covers the corrupt-file
        // case, this covers every other IOException.
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map(::decodeSettings)

    private fun decodeSettings(prefs: Preferences): AppSettings {
        val sourceSelection = decodeStoredSourceSelection(prefs[KEY_ENABLED_SOURCES])
        return AppSettings(
                preferredSource = prefs[KEY_PREFERRED_SOURCE]
                    ?.let { catching { SourcePreference.valueOf(it) }.getOrNull() }
                    ?: SourcePreference.AUTO,
                enabledSources = sourceSelection.sourceNames,
                discoverySourceMode = if (sourceSelection.unknownOnly) {
                    DiscoverySourceMode.EXPLICIT
                } else {
                    prefs[KEY_DISCOVERY_SOURCE_MODE]
                        ?.let { catching { DiscoverySourceMode.valueOf(it) }.getOrNull() }
                        ?: DiscoverySourceMode.DEFAULT
                },
                browseSort = prefs[KEY_BROWSE_SORT]
                    ?.let { catching { BrowseSort.valueOf(it) }.getOrNull() }
                    ?: BrowseSort.NEWEST,
                playbackSpeed = prefs[KEY_PLAYBACK_SPEED] ?: 1.0f,
                skipIntervalSeconds = prefs[KEY_SKIP_INTERVAL] ?: 30,
                cacheLimitBytes = prefs[KEY_CACHE_LIMIT] ?: AppSettings.DEFAULT_CACHE_LIMIT_BYTES,
                autoCleanup = prefs[KEY_AUTO_CLEANUP] ?: true,
                absUrl = prefs[KEY_ABS_URL] ?: "",
                absUsername = prefs[org.readaloud.app.data.remote.abs.AbsPrefs.USER] ?: "",
                absLibraryId = prefs[KEY_ABS_LIBRARY_ID] ?: "",
                absFolderId = prefs[KEY_ABS_FOLDER_ID] ?: "",
                absWifiOnly = prefs[KEY_ABS_WIFI_ONLY] ?: false,
                downloadWifiOnly = prefs[KEY_DOWNLOAD_WIFI_ONLY] ?: false,
                downloadDestination = prefs[KEY_DOWNLOAD_DESTINATION]
                    ?.let { catching { DownloadDestination.valueOf(it) }.getOrNull() }
                    ?: DownloadDestination.ASK,
                rememberDownloadDestination = prefs[KEY_REMEMBER_DESTINATION] ?: false,
                preferredLanguages = prefs[KEY_PREFERRED_LANGUAGES]
                    ?.split(',')
                    ?.map { it.trim() }
                    ?.filter { it.isNotEmpty() }
                    .orEmpty(),
                narrationPreference = prefs[KEY_NARRATION_PREFERENCE]
                    ?.let { catching { NarrationPreference.valueOf(it) }.getOrNull() }
                    ?: NarrationPreference.ANY,
            skippedSeriesIds = prefs[KEY_SKIPPED_SERIES]
                ?.split(',')
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                .orEmpty(),
            dismissedRecommendations = prefs[KEY_DISMISSED_RECS]
                ?.split(',')
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                .orEmpty(),
            enrichmentEnabled = prefs[KEY_ENRICHMENT_ENABLED] ?: false,
            youtubeCopyToServerEnabled = prefs[KEY_YOUTUBE_COPY_TO_SERVER] ?: false,
            expansionDisclosureAccepted = prefs[KEY_EXPANSION_DISCLOSURE] ?: false,
            hiddenShelves = prefs[KEY_HIDDEN_SHELVES]
                ?.split(',')
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                .orEmpty(),
            // New releases now lives in the pinned profile block. Don't leave an invisible reorder slot.
            shelfOrder = PopularShelfMigration.apply(
                prefs[KEY_SHELF_ORDER]
                    ?.split(',')
                    ?.map { it.trim() }
                    ?.filter { it.isNotEmpty() }
                    .orEmpty(),
            ).filterNot { it == "RECENTLY_AVAILABLE" },
            sourcePriority = decodeSourcePriority(prefs),
            updateNotificationsEnabled = prefs[KEY_UPDATE_NOTIFICATIONS] ?: false,
            mutedUpdateTypes = prefs[KEY_MUTED_UPDATE_TYPES]
                ?.split(',')
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                .orEmpty(),
            updateDigest = prefs[KEY_UPDATE_DIGEST]
                ?.let { org.readaloud.app.domain.model.UpdateDigest.fromStored(it) }
                ?: org.readaloud.app.domain.model.UpdateDigest.OFF,
            discoveryInterestGenreIds = prefs[KEY_DISCOVERY_INTEREST_GENRES]
                ?.split(',')
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                .orEmpty(),
            discoveryFavourites = prefs[KEY_DISCOVERY_FAVOURITES]?.let { encoded ->
                org.readaloud.app.util.catching { Json.decodeFromString<List<DiscoveryFavourite>>(encoded) }.getOrNull()
            }.orEmpty(),
            discoveryInterestSetupDone = prefs[KEY_DISCOVERY_INTEREST_SETUP] ?: false,
            includeExternalInRecommendations = prefs[KEY_DISCOVERY_EXTERNAL_IN_RECS] ?: false,
            searchProviders = ExternalProviderId.searchable.filterTo(mutableSetOf()) {
                it.name !in prefs[DISABLED_SEARCH_PROVIDERS].orEmpty()
            },
            searchExternalServices = prefs[KEY_DISCOVERY_SEARCH_EXTERNAL] ?: true,
            externalSearchDisclosureSeen = prefs[KEY_DISCOVERY_DISCLOSURE_SEEN] ?: false,
            discoveryStorefront = prefs[KEY_DISCOVERY_STOREFRONT] ?: "AUTO",
            sleepRewindSeconds = (prefs[KEY_SLEEP_REWIND_SECONDS] ?: 30).coerceAtLeast(0),
            autoSleepEnabled = prefs[KEY_AUTO_SLEEP_ENABLED] ?: false,
            autoSleepStartMinutes = prefs[KEY_AUTO_SLEEP_START] ?: 22 * 60,
            autoSleepEndMinutes = prefs[KEY_AUTO_SLEEP_END] ?: 6 * 60,
            shakeMode = prefs[KEY_SHAKE_MODE] ?: "OFF",
            shakeSensitivity = prefs[KEY_SHAKE_SENSITIVITY] ?: "MEDIUM",
            defaultPlaybackPitchSemitones = (prefs[KEY_DEFAULT_PITCH] ?: 0).coerceIn(-6, 6),
            playbackPitchByBook = prefs.pitchByBook(),
            skipSilenceEnabled = prefs[KEY_SKIP_SILENCE] ?: false,
        )
    }

    override suspend fun setEnabledSources(sources: List<String>) {
        dataStore.edit { it[KEY_ENABLED_SOURCES] = sources.joinToString(",") }
    }

    /**
     * M29 (F3.10): read-modify-write of the enabled-source list inside ONE
     * edit. Carries the collapse rule from the settings screen (design 4.1):
     * an explicit list collapses to the empty "all enabled" DEFAULT only when
     * it equals the default set and holds no opt-in source. EVERYTHING ELSE -
     * including the now-empty list of a final provider switched off - is
     * EXPLICIT (D02 policy): the empty list alone keeps its legacy DEFAULT
     * meaning for installs that never toggled, so the mode marker is what
     * makes "all sources off" survive restart and migration. The list being
     * modified is the EFFECTIVE one, exactly like the original screen logic.
     */
    override suspend fun setSourceEnabled(sourceName: String, enabled: Boolean) {
        dataStore.edit { prefs ->
            val settings = decodeSettings(prefs)
            val current = DiscoveryScope.selectedSourceNames(settings).toMutableList()
            if (enabled) {
                if (sourceName !in current) current.add(sourceName)
            } else {
                current.remove(sourceName)
            }
            val collapsesToDefault =
                current.toSet() == DiscoveryScope.defaultEnabledNames(settings) &&
                    current.none { it in DiscoveryScope.optInNames }
            if (collapsesToDefault) {
                prefs[KEY_ENABLED_SOURCES] = ""
                prefs[KEY_DISCOVERY_SOURCE_MODE] = DiscoverySourceMode.DEFAULT.name
            } else {
                prefs[KEY_ENABLED_SOURCES] = current.joinToString(",")
                prefs[KEY_DISCOVERY_SOURCE_MODE] = DiscoverySourceMode.EXPLICIT.name
            }
        }
    }

    override suspend fun addSkippedSeriesId(id: String) {
        dataStore.edit { prefs ->
            val current = decodeSettings(prefs).skippedSeriesIds
            if (id !in current) prefs[KEY_SKIPPED_SERIES] = (current + id).joinToString(",")
        }
    }

    override suspend fun removeSkippedSeriesId(id: String) {
        dataStore.edit { prefs ->
            val current = decodeSettings(prefs).skippedSeriesIds
            prefs[KEY_SKIPPED_SERIES] = (current - id).joinToString(",")
        }
    }

    override suspend fun addPreferredLanguage(tag: String) {
        dataStore.edit { prefs ->
            val current = decodeSettings(prefs).preferredLanguages
            if (tag !in current) prefs[KEY_PREFERRED_LANGUAGES] = (current + tag).joinToString(",")
        }
    }

    override suspend fun removePreferredLanguage(tag: String) {
        dataStore.edit { prefs ->
            val current = decodeSettings(prefs).preferredLanguages
            prefs[KEY_PREFERRED_LANGUAGES] = (current - tag).joinToString(",")
        }
    }

    override suspend fun clearPreferredLanguages() {
        dataStore.edit { prefs -> prefs[KEY_PREFERRED_LANGUAGES] = "" }
    }

    override suspend fun clearHiddenShelves() {
        dataStore.edit { prefs -> prefs[KEY_HIDDEN_SHELVES] = "" }
    }

    /** Shelf defaults in ONE edit (re-check MINOR-6): nothing hidden, no custom order. */
    override suspend fun restoreShelfDefaults() {
        dataStore.edit { prefs ->
            prefs[KEY_HIDDEN_SHELVES] = ""
            prefs[KEY_SHELF_ORDER] = ""
        }
    }

    override suspend fun setShelfHidden(typeName: String, visible: Boolean) {
        dataStore.edit { prefs ->
            val hidden = decodeSettings(prefs).hiddenShelves.toMutableList()
            if (visible) hidden.remove(typeName) else if (typeName !in hidden) hidden.add(typeName)
            prefs[KEY_HIDDEN_SHELVES] = hidden.joinToString(",")
        }
    }

    private fun decodeSourcePriority(prefs: Preferences): SourcePriority {
        fun <T : Enum<T>> ordered(value: String?, defaults: List<T>): List<T> =
            (value.orEmpty().split(',').mapNotNull { name -> defaults.firstOrNull { it.name == name } } +
                defaults).distinct()

        return SourcePriority(
            categories = ordered(prefs[KEY_LISTENING_CATEGORIES], ListeningCategory.entries),
            providers = ListeningCategory.entries.associateWith { category ->
                ordered(prefs[listeningProviderKey(category)], category.sources)
            },
        )
    }

    override suspend fun moveSourcePriority(category: ListeningCategory, source: BookSource?, by: Int) {
        dataStore.edit { prefs ->
            val priority = decodeSourcePriority(prefs).move(category, source, by)
            if (source == null) {
                prefs[KEY_LISTENING_CATEGORIES] = priority.categories.joinToString(",") { it.name }
            } else {
                prefs[listeningProviderKey(category)] = priority.providersIn(category).joinToString(",") { it.name }
            }
        }
    }

    private fun listeningProviderKey(category: ListeningCategory) =
        stringPreferencesKey("listening_priority_providers_${category.name.lowercase()}")

    override suspend fun moveShelf(typeName: String, up: Boolean) {
        dataStore.edit { prefs ->
            val settings = decodeSettings(prefs)
            val current = settings.shelfOrder
                .ifEmpty { org.readaloud.app.domain.model.DEFAULT_SHELF_ORDER.map { it.name } }
                .toMutableList()
            val index = current.indexOf(typeName)
            if (index < 0) return@edit
            val target = if (up) index - 1 else index + 1
            if (target !in current.indices) return@edit
            current.removeAt(index)
            current.add(target, typeName)
            prefs[KEY_SHELF_ORDER] = current.joinToString(",")
        }
    }

    override suspend fun setUpdateTypeMuted(typeName: String, muted: Boolean) {
        dataStore.edit { prefs ->
            val mutedList = decodeSettings(prefs).mutedUpdateTypes.toMutableList()
            if (muted) {
                if (typeName !in mutedList) mutedList.add(typeName)
            } else {
                mutedList.remove(typeName)
            }
            prefs[KEY_MUTED_UPDATE_TYPES] = mutedList.joinToString(",")
        }
    }

    override suspend fun setBrowseSort(sort: BrowseSort) {
        dataStore.edit { it[KEY_BROWSE_SORT] = sort.name }
    }

    override suspend fun setPlaybackSpeed(speed: Float) {
        dataStore.edit { it[KEY_PLAYBACK_SPEED] = speed }
    }

    override suspend fun setSkipIntervalSeconds(seconds: Int) {
        dataStore.edit { it[KEY_SKIP_INTERVAL] = seconds }
    }

    override suspend fun setCacheLimitBytes(bytes: Long) {
        dataStore.edit { it[KEY_CACHE_LIMIT] = bytes }
    }

    override suspend fun setAutoCleanup(enabled: Boolean) {
        dataStore.edit { it[KEY_AUTO_CLEANUP] = enabled }
    }

    override suspend fun setAbsLibraryId(id: String) {
        dataStore.edit { it[KEY_ABS_LIBRARY_ID] = id }
    }

    override suspend fun setAbsFolderId(id: String) {
        dataStore.edit { it[KEY_ABS_FOLDER_ID] = id }
    }

    /** Library + folder in one edit (F3.4/F3.10): readers never see a mixed selection. */
    override suspend fun setAbsLibrarySelection(libraryId: String, folderId: String) {
        dataStore.edit { prefs ->
            prefs[KEY_ABS_LIBRARY_ID] = libraryId
            prefs[KEY_ABS_FOLDER_ID] = folderId
        }
    }

    /**
     * Everything the ABS connection owns in the settings store, one edit
     * (F3.9/F3.10): URL, library, folder and the remembered download
     * destination (back to "ask every time").
     */
    override suspend fun clearAbsConnection() {
        dataStore.edit { prefs ->
            prefs[KEY_ABS_URL] = ""
            prefs[KEY_ABS_LIBRARY_ID] = ""
            prefs[KEY_ABS_FOLDER_ID] = ""
            prefs[KEY_DOWNLOAD_DESTINATION] = DownloadDestination.ASK.name
            prefs[KEY_REMEMBER_DESTINATION] = false
        }
    }

    override suspend fun setAbsWifiOnly(enabled: Boolean) {
        dataStore.edit { it[KEY_ABS_WIFI_ONLY] = enabled }
    }

    override suspend fun setDownloadDestination(destination: DownloadDestination) {
        dataStore.edit { it[KEY_DOWNLOAD_DESTINATION] = destination.name }
    }

    override suspend fun setRememberDownloadDestination(remember: Boolean) {
        dataStore.edit { it[KEY_REMEMBER_DESTINATION] = remember }
    }

    override suspend fun setPreferredLanguages(languages: List<String>) {
        dataStore.edit { it[KEY_PREFERRED_LANGUAGES] = languages.joinToString(",") }
    }

    override suspend fun setNarrationPreference(preference: NarrationPreference) {
        dataStore.edit { it[KEY_NARRATION_PREFERENCE] = preference.name }
    }

    override suspend fun setSkippedSeriesIds(ids: List<String>) {
        dataStore.edit { it[KEY_SKIPPED_SERIES] = ids.joinToString(",") }
    }

    /** One dismissed recommendation per edit (re-check MINOR-6, M29). */
    override suspend fun addDismissedRecommendation(key: String) {
        dataStore.edit { prefs ->
            val current = decodeSettings(prefs).dismissedRecommendations
            if (key !in current) prefs[KEY_DISMISSED_RECS] = (current + key).joinToString(",")
        }
    }

    override suspend fun removeDismissedRecommendation(key: String) {
        dataStore.edit { prefs ->
            val current = decodeSettings(prefs).dismissedRecommendations
            prefs[KEY_DISMISSED_RECS] = (current - key).joinToString(",")
        }
    }

    override suspend fun setEnrichmentEnabled(enabled: Boolean) {
        dataStore.edit { it[KEY_ENRICHMENT_ENABLED] = enabled }
    }

    override suspend fun setYoutubeCopyToServerEnabled(enabled: Boolean) {
        dataStore.edit { it[KEY_YOUTUBE_COPY_TO_SERVER] = enabled }
    }

    override suspend fun setExpansionDisclosureAccepted(accepted: Boolean) {
        dataStore.edit { it[KEY_EXPANSION_DISCLOSURE] = accepted }
    }

    override suspend fun setShelfOrder(types: List<String>) {
        dataStore.edit { it[KEY_SHELF_ORDER] = types.joinToString(",") }
    }

    override suspend fun setUpdateNotificationsEnabled(enabled: Boolean) {
        dataStore.edit { it[KEY_UPDATE_NOTIFICATIONS] = enabled }
    }

    override suspend fun setMutedUpdateTypes(types: List<String>) {
        dataStore.edit { it[KEY_MUTED_UPDATE_TYPES] = types.joinToString(",") }
    }

    override suspend fun setUpdateDigest(digest: org.readaloud.app.domain.model.UpdateDigest) {
        dataStore.edit { it[KEY_UPDATE_DIGEST] = digest.name }
    }

    override suspend fun lastDigestAt(): Long? =
        dataStore.dataWithIoFallback().first()[KEY_LAST_DIGEST_AT]

    override suspend fun setLastDigestAt(epochMs: Long) {
        dataStore.edit { it[KEY_LAST_DIGEST_AT] = epochMs }
    }

    override suspend fun setDiscoveryInterestGenreIds(ids: List<String>) {
        dataStore.edit { it[KEY_DISCOVERY_INTEREST_GENRES] = ids.joinToString(",") }
    }

    override suspend fun saveDiscoveryInterests(ids: List<String>, favourites: List<DiscoveryFavourite>) {
        val chosen = favourites.take(30).map { it.copy(title = it.title.trim().take(300), author = it.author.trim().take(300)) }
            .filter { it.title.isNotEmpty() }.distinctBy(DiscoveryFavourite::identity)
        dataStore.edit {
            it[KEY_DISCOVERY_INTEREST_GENRES] = ids.distinct().joinToString(",")
            it[KEY_DISCOVERY_FAVOURITES] = Json.encodeToString(chosen)
            it[KEY_DISCOVERY_INTEREST_SETUP] = true
        }
    }

    override suspend fun setDiscoveryInterestSetupDone(done: Boolean) {
        dataStore.edit { it[KEY_DISCOVERY_INTEREST_SETUP] = done }
    }

    override suspend fun setIncludeExternalInRecommendations(enabled: Boolean) {
        dataStore.edit { it[KEY_DISCOVERY_EXTERNAL_IN_RECS] = enabled }
    }

    override suspend fun setSearchProvider(provider: org.readaloud.app.domain.model.ExternalProviderId, enabled: Boolean) {
        dataStore.edit { prefs ->
            val disabled = prefs[DISABLED_SEARCH_PROVIDERS].orEmpty()
            prefs[DISABLED_SEARCH_PROVIDERS] = if (enabled) disabled - provider.name else disabled + provider.name
        }
    }

    override suspend fun setSearchExternalServices(enabled: Boolean) {
        dataStore.edit { it[KEY_DISCOVERY_SEARCH_EXTERNAL] = enabled }
    }

    override suspend fun setExternalSearchDisclosureSeen(seen: Boolean) {
        dataStore.edit { it[KEY_DISCOVERY_DISCLOSURE_SEEN] = seen }
    }

    override suspend fun setDiscoveryStorefront(storefront: String) {
        dataStore.edit { it[KEY_DISCOVERY_STOREFRONT] = storefront }
    }

    private companion object {
        val KEY_PREFERRED_SOURCE = stringPreferencesKey("preferred_source") // legacy, decoded but unused
        val KEY_ENABLED_SOURCES = stringPreferencesKey("enabled_sources")
        val KEY_DISCOVERY_SOURCE_MODE = stringPreferencesKey("discovery_source_mode")
        val KEY_BROWSE_SORT = stringPreferencesKey("browse_sort")
        val KEY_PLAYBACK_SPEED = floatPreferencesKey("playback_speed")
        val KEY_SKIP_INTERVAL = intPreferencesKey("skip_interval_seconds")
        val KEY_CACHE_LIMIT = longPreferencesKey("cache_limit_bytes")
        val KEY_AUTO_CLEANUP = booleanPreferencesKey("auto_cleanup")
        val KEY_ABS_URL = stringPreferencesKey("abs_url")
        val KEY_ABS_LIBRARY_ID = stringPreferencesKey("abs_library_id")
        val KEY_ABS_FOLDER_ID = stringPreferencesKey("abs_folder_id")
        val KEY_ABS_WIFI_ONLY = booleanPreferencesKey("abs_wifi_only")
        val KEY_DOWNLOAD_WIFI_ONLY = booleanPreferencesKey("download_wifi_only")
        val KEY_DOWNLOAD_DESTINATION = stringPreferencesKey("download_destination")
        val KEY_REMEMBER_DESTINATION = booleanPreferencesKey("remember_destination")
        val KEY_PREFERRED_LANGUAGES = stringPreferencesKey("preferred_languages")
        val KEY_NARRATION_PREFERENCE = stringPreferencesKey("narration_preference")
        val KEY_SKIPPED_SERIES = stringPreferencesKey("skipped_series")
        val KEY_DISMISSED_RECS = stringPreferencesKey("dismissed_recommendations")
        val KEY_ENRICHMENT_ENABLED = booleanPreferencesKey("enrichment_enabled")
        val KEY_YOUTUBE_COPY_TO_SERVER = booleanPreferencesKey("youtube_copy_to_server_enabled")
        val KEY_EXPANSION_DISCLOSURE = booleanPreferencesKey("expansion_disclosure_accepted")
        val KEY_HIDDEN_SHELVES = stringPreferencesKey("hidden_shelves")
        val KEY_LISTENING_CATEGORIES = stringPreferencesKey("listening_priority_categories")
        val KEY_SHELF_ORDER = stringPreferencesKey("shelf_order")
        val KEY_UPDATE_NOTIFICATIONS = booleanPreferencesKey("update_notifications")
        val KEY_MUTED_UPDATE_TYPES = stringPreferencesKey("muted_update_types")
        val KEY_UPDATE_DIGEST = stringPreferencesKey("update_digest")
        val KEY_LAST_DIGEST_AT = longPreferencesKey("last_digest_at")
        val KEY_DISCOVERY_INTEREST_GENRES = stringPreferencesKey("discovery_interest_genre_ids")
        val KEY_DISCOVERY_FAVOURITES = stringPreferencesKey("discovery_favourites")
        val KEY_DISCOVERY_INTEREST_SETUP = booleanPreferencesKey("discovery_interest_setup_done")
        val KEY_DISCOVERY_EXTERNAL_IN_RECS = booleanPreferencesKey("include_external_in_recommendations")
        val DISABLED_SEARCH_PROVIDERS = androidx.datastore.preferences.core.stringSetPreferencesKey("disabled_search_providers")
        val KEY_DISCOVERY_SEARCH_EXTERNAL = booleanPreferencesKey("search_external_services")
        val KEY_DISCOVERY_DISCLOSURE_SEEN = booleanPreferencesKey("external_search_disclosure_seen")
        val KEY_DISCOVERY_STOREFRONT = stringPreferencesKey("discovery_storefront")
    }
}