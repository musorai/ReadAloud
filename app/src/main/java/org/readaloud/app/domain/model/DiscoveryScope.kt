// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

/**
 * Effective discovery scope (unified catalogue design 4.1/7.1).
 *
 * [AppSettings.enabledSources] lists BookSource names. Its empty meaning is
 * qualified by [AppSettings.discoverySourceMode]: DEFAULT (legacy/absent) an
 * empty list means every default-enabled source; EXPLICIT an empty list is
 * the persisted "all sources off" state (D02 policy row "Final provider
 * switched off") and resolves to ZERO eligible sources. The lenient default
 * matters for migration: existing installs without the mode key get "all
 * enabled" without any settings write, and the legacy preferred-source value
 * is never converted into the only enabled provider (design 4.3).
 * Audiobookshelf is discovery-eligible only when its normalized account is
 * configured (URL and username), on top of the list.
 *
 * Opt-in sources ([OPT_IN_SOURCES], currently Knigavuhe, Яндекс Книги,
 * libro.fm and Litres) NEVER join the empty-list default: they are enabled
 * exclusively when explicitly listed (Knigavuhe provider design 2: "disabled
 * until the user opts in"). The ABS configured-gate and the Knigavuhe opt-in
 * gate are the same pattern.
 */
object DiscoveryScope {

    /** Sources that join discovery only when explicitly listed. */
    // Litres joins the opt-in set (LITRES_PROVIDER_DESIGN 4): never part
    // of the empty-list default; the toggle gates the anonymous tier alone.
    val OPT_IN_SOURCES: Set<BookSource> =
        setOf(BookSource.KNIGAVUHE, BookSource.YANDEX_BOOKS, BookSource.LIBRO_FM, BookSource.LITRES, BookSource.YOUTUBE)

    val optInNames: Set<String> get() = OPT_IN_SOURCES.map { it.name }.toSet()

    /** Edit saved membership without dropping a provider that is temporarily unavailable. */
    fun selectedSourceNames(settings: AppSettings): List<String> =
        if (settings.enabledSources.isNotEmpty() || settings.discoverySourceMode == DiscoverySourceMode.EXPLICIT) {
            settings.enabledSources
        } else {
            enabledSources(settings).map { it.name }
        }

    fun enabledSources(settings: AppSettings): List<BookSource> {
        val stored = settings.enabledSources
        if (stored.isEmpty()) {
            // EXPLICIT empty is the persisted all-off state: zero eligible
            // sources, zero eligible requests (D02 policy). DEFAULT (or the
            // absent legacy key) keeps the lenient all-default-enabled read.
            if (settings.discoverySourceMode == DiscoverySourceMode.EXPLICIT) return emptyList()
        }
        return BookSource.entries.filter { source ->
            val listed = if (source in OPT_IN_SOURCES) {
                // Opt-in: the empty default never includes it.
                source.name in stored
            } else {
                stored.isEmpty() || source.name in stored
            }
            listed && (
                !source.isPrivateSource() || source.normalizedAccountKey(
                    settings.absUrl,
                    settings.absUsername,
                    settings.absLibraryId,
                ) != null
            )
        }
    }

    /**
     * The names enabled under the empty-list DEFAULT (opt-in sources excluded,
     * ABS only when configured). The settings toggle collapses to the default
     * ONLY when the new list equals exactly this set and holds no opt-in
     * source (review finding 5: collapsing whenever the list covers all
     * eligible names would immediately switch a freshly enabled opt-in source
     * back off). The read always forces DEFAULT: the caller's EXPLICIT mode
     * must never make the default set look empty.
     */
    fun defaultEnabledNames(settings: AppSettings): Set<String> =
        enabledSources(
            settings.copy(
                enabledSources = emptyList(),
                discoverySourceMode = DiscoverySourceMode.DEFAULT,
            ),
        ).map { it.name }.toSet()

    fun firstEnabled(settings: AppSettings): BookSource? = enabledSources(settings).firstOrNull()

    fun isEnabled(source: BookSource, settings: AppSettings): Boolean = source in enabledSources(settings)

    /**
     * Names eligible for the settings toggles (enabled by the list, ABS only
     * when configured). The toggle handler collapses a full list back to the
     * empty "all enabled" default.
     */
    fun eligibleNames(settings: AppSettings): Set<String> =
        enabledSources(settings).map { it.name }.toSet()
}
