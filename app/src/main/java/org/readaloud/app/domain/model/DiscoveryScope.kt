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
 */
object DiscoveryScope {

    fun enabledSources(settings: AppSettings): List<BookSource> =
        BookSource.entries.filter { source ->
            val listed = settings.enabledSources.isEmpty() || source.name in settings.enabledSources
            listed && (source != BookSource.ABS_SERVER || settings.absUrl.isNotBlank())
        }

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
