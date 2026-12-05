package org.readaloud.app.domain.model

/** How the app picks the default search source. AUTO follows the device language. */
enum class SourcePreference {
    AUTO,
    LIBRIVOX,
    AKNINGA,
}

/** Order applied to browse lists (idle / genre). Text search keeps relevance. */
enum class BrowseSort {
    NEWEST,
    TITLE,
    AUTHOR,
}

data class AppSettings(
    val preferredSource: SourcePreference = SourcePreference.AUTO,
    val browseSort: BrowseSort = BrowseSort.NEWEST,
    val playbackSpeed: Float = 1.0f,
    val skipIntervalSeconds: Int = 30,
    val cacheLimitBytes: Long = DEFAULT_CACHE_LIMIT_BYTES,
    val autoCleanup: Boolean = true,
) {
    companion object {
        const val DEFAULT_CACHE_LIMIT_BYTES = 2L * 1024 * 1024 * 1024 // 2 GB
    }
}