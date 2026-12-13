package org.readaloud.app.domain.model

/**
 * Effective discovery scope (unified catalogue design 4.1/7.1).
 *
 * [AppSettings.enabledSources] lists BookSource names; an empty list means
 * every implemented source is enabled. The lenient default matters for
 * migration: existing installs get "all enabled" without any settings write,
 * and the legacy preferred-source value is never converted into the only
 * enabled provider (design 4.3). Audiobookshelf is discovery-eligible only
 * when a server is configured, on top of the list.
 *
 * Opt-in sources ([OPT_IN_SOURCES], currently Knigavuhe and Яндекс Книги)
 * NEVER join the empty-list default: they are enabled exclusively when
 * explicitly listed (Knigavuhe provider design 2: "disabled until the user
 * opts in"). The ABS configured-gate and the Knigavuhe opt-in gate are the
 * same pattern.
 */
object DiscoveryScope {

    /** Sources that join discovery only when explicitly listed. */
    // Litres joins the opt-in set (LITRES_PROVIDER_DESIGN 4): never part
    // of the empty-list default; the toggle gates the anonymous tier alone.
    val OPT_IN_SOURCES: Set<BookSource> =
        setOf(BookSource.KNIGAVUHE, BookSource.YANDEX_BOOKS, BookSource.LIBRO_FM, BookSource.LITRES)

    val optInNames: Set<String> get() = OPT_IN_SOURCES.map { it.name }.toSet()

    fun enabledSources(settings: AppSettings): List<BookSource> =
        BookSource.entries.filter { source ->
            val listed = if (source in OPT_IN_SOURCES) {
                // Opt-in: the empty default never includes it.
                source.name in settings.enabledSources
            } else {
                settings.enabledSources.isEmpty() || source.name in settings.enabledSources
            }
            listed && (source != BookSource.ABS_SERVER || settings.absUrl.isNotBlank())
        }

    /**
     * The names enabled under the empty-list default (opt-in sources excluded,
     * ABS only when configured). The settings toggle collapses to the default
     * ONLY when the new list equals exactly this set and holds no opt-in
     * source (review finding 5: collapsing whenever the list covers all
     * eligible names would immediately switch a freshly enabled opt-in source
     * back off).
     */
    fun defaultEnabledNames(settings: AppSettings): Set<String> =
        enabledSources(settings.copy(enabledSources = emptyList())).map { it.name }.toSet()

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
