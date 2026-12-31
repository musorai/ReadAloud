// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

/**
 * RETIRED by the unified catalogue (design 4.1): the default-source choice is
 * gone; discovery uses [AppSettings.enabledSources]. The enum and its legacy
 * setting key remain only so old installs decode leniently; no code path
 * resolves a source from it any more.
 */
enum class SourcePreference {
    AUTO,
    LIBRIVOX,
    AKNINGA,
    // See BookSource comment: the literal AUDIOBOOKSHELF mis-resolves as an enum
    // member in this toolchain; ABS_SERVER compiles. User-facing name unchanged.
    ABS_SERVER,
    INTERNET_ARCHIVE,
}

/** Where a whole-book download goes when the user has not chosen per download. */
enum class DownloadDestination {
    ASK,
    DEVICE,
    SERVER,
    BOTH,
}

/**
 * How synthetic narration is treated in discovery. HUMAN_ONLY hides SYNTHETIC
 * recordings but keeps UNKNOWN with its label (unknown is never silently treated
 * as human); ANY shows all with labels. Product doc section 4.
 */
enum class NarrationPreference {
    ANY,
    HUMAN_ONLY,
}

/** Order applied to browse lists (idle / genre). Text search keeps relevance. */
enum class BrowseSort {
    NEWEST,
    TITLE,
    AUTHOR,
}

/**
 * How [AppSettings.enabledSources] decodes (D02 discovery policy, plan
 * "Discovery policy and provider evidence"). DEFAULT is the legacy meaning:
 * the key is absent (or pre-dates the mode) and an empty list means "every
 * default-enabled source" - existing installs migrate without a write.
 * EXPLICIT means the stored list is the whole truth, INCLUDING the empty
 * list: "final provider switched off" persists EXPLICIT empty across
 * restart and migration, and only an explicit re-enable (or re-enabling the
 * exact default set) changes it.
 */
enum class DiscoverySourceMode {
    DEFAULT,
    EXPLICIT,
}

data class AppSettings(
    val preferredSource: SourcePreference = SourcePreference.AUTO,
    val browseSort: BrowseSort = BrowseSort.NEWEST,
    val playbackSpeed: Float = 1.0f,
    val skipIntervalSeconds: Int = 30,
    val cacheLimitBytes: Long = DEFAULT_CACHE_LIMIT_BYTES,
    val autoCleanup: Boolean = true,
    /** Audiobookshelf connection (empty URL = not configured). */
    val absUrl: String = "",
    val absUsername: String = "",
    val absLibraryId: String = "",
    val absFolderId: String = "",
    val absWifiOnly: Boolean = false,
    /** Device audio downloads use unmetered networks independently of ABS uploads. */
    val downloadWifiOnly: Boolean = false,
    val downloadDestination: DownloadDestination = DownloadDestination.ASK,
    val rememberDownloadDestination: Boolean = false,
    /**
     * Preferred audiobook languages as normalised tags (e.g. "en", "de"). Empty
     * means all languages. Independent of the app interface locale (product doc
     * section 4); kept as-is unless the user changes it.
     */
    val preferredLanguages: List<String> = emptyList(),
    val narrationPreference: NarrationPreference = NarrationPreference.ANY,
    /**
     * Series the listener explicitly skipped on the Continue Your Series shelf
     * (plan Task 13.4). Skipping hides the lane row; it is reversible and never
     * touches follows, books, or playback state.
     */
    val skippedSeriesIds: List<String> = emptyList(),
    /**
     * Recommendation keys ("SOURCE:id") the listener explicitly dismissed
     * ("Not interested"). Dismissal suppresses and persists, with undo at the
     * moment of dismissal; it never touches playback history (plan Task 15.2).
     */
    val dismissedRecommendations: List<String> = emptyList(),
    /**
     * Opt-in metadata enrichment (plan Task 16.1). Default off: with it off no
     * enrichment request ever leaves the device. When on, only the
     * bibliographic query (title, author) is sent to the provider.
     */
    val enrichmentEnabled: Boolean = false,
    /**
     * Expanded discovery disclosure (unified catalogue design 5.4, owner
     * decision 2026-12-07: per-query consent). The one-time disclosure is
     * shown on the first expanded use; the flag records that the listener
     * has seen it. Every expansion remains a deliberate per-query action.
     */
    val expansionDisclosureAccepted: Boolean = false,
    /**
     * Shelf preferences (plan Task 11.x, completed with the Phase 15 default
     * order): hidden shelf type names and an explicit order of type names.
     * Empty order means the default order. Hiding a shelf never deletes its
     * data; it only removes the Home lane.
     */
    val hiddenShelves: List<String> = emptyList(),
    val shelfOrder: List<String> = emptyList(),
    val sourcePriority: SourcePriority = SourcePriority(),
    /**
     * Update notifications (plan Task 15.3): opt-in, default off. The master
     * switch gates everything; [mutedUpdateTypes] holds the FollowEntityType
     * names the listener muted (empty = all types on); [updateDigest] selects
     * off / daily / weekly delivery of the summary notification. The in-app
     * feed stays useful in every mode, and with permission denied nothing is
     * posted (the feed is the contract).
     */
    val updateNotificationsEnabled: Boolean = false,
    val mutedUpdateTypes: List<String> = emptyList(),
    val updateDigest: UpdateDigest = UpdateDigest.OFF,
    /**
     * Discovery scope (unified catalogue design 4.1): BookSource names enabled
     * for search, browse, Home discovery and update scans. Empty = every
     * implemented source enabled (lenient default for installs predating the
     * setting). Audiobookshelf additionally requires a configured server.
     * [discoverySourceMode] qualifies the empty list: EXPLICIT empty is the
     * persisted "all sources off" state, not the lenient default.
     */
    val enabledSources: List<String> = emptyList(),
    val discoverySourceMode: DiscoverySourceMode = DiscoverySourceMode.DEFAULT,
    /**
     * Discovery personalization (discovery design "Settings and migration").
     * Canonical genre IDs from [DiscoveryGenres], the interests-setup marker,
     * the recommendation mode, the external-search switch and its disclosure
     * marker, and the manual marketplace storefront ("AUTO" resolves from the
     * device region). All defaults keep existing behaviour for installs that
     * predate the feature.
     */
    val discoveryInterestGenreIds: List<String> = emptyList(),
    val discoveryFavourites: List<DiscoveryFavourite> = emptyList(),
    val discoveryInterestSetupDone: Boolean = false,
    val includeExternalInRecommendations: Boolean = false,
    val searchExternalServices: Boolean = true,
    val searchProviders: Set<ExternalProviderId> = ExternalProviderId.searchable,
    val externalSearchDisclosureSeen: Boolean = false,
    val discoveryStorefront: String = "AUTO",
    /**
     * Separate opt-in gate for copying YouTube audio to the user's Audiobookshelf
     * server (owner decision 2026-12-22). Default OFF: copy buttons/workers refuse
     * YouTube copies until the user explicitly enables this in Settings. Requires
     * a configured ABS server to take effect. Stored in DataStore (no Room migration).
     */
    val youtubeCopyToServerEnabled: Boolean = false,
    /** D12 preferences/defaults only; the armed timer and its fade live in PlaybackSessionHolder. */
    val sleepRewindSeconds: Int = 30,
    val autoSleepEnabled: Boolean = false,
    val autoSleepStartMinutes: Int = 22 * 60,
    val autoSleepEndMinutes: Int = 6 * 60,
    val shakeMode: String = "OFF",
    val shakeSensitivity: String = "MEDIUM",
    val defaultPlaybackPitchSemitones: Int = 0,
    /** Per-book semitone overrides keyed by "SOURCE:bookId"; values are clamped to ±6. */
    val playbackPitchByBook: Map<String, Int> = emptyMap(),
    val skipSilenceEnabled: Boolean = false,
) {
    companion object {
        // M30: decimal gigabytes, the SAME unit the Settings chips use, so the
        // default (2 GB) is one of the chips and the chip row reflects it.
        const val DEFAULT_CACHE_LIMIT_BYTES = 2L * 1_000_000_000 // 2 GB
    }
}

/** Delivery cadence for the updates summary notification. */
enum class UpdateDigest {
    OFF,
    DAILY,
    WEEKLY,
    ;

    companion object {
        fun fromStored(value: String?): UpdateDigest =
            entries.firstOrNull { it.name == value } ?: OFF
    }
}