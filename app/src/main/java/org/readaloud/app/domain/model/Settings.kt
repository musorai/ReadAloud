package org.readaloud.app.domain.model

/** How the app picks the default search source. AUTO follows the device language. */
enum class SourcePreference {
    AUTO,
    LIBRIVOX,
    AKNINGA,
    // See BookSource comment: the literal AUDIOBOOKSHELF mis-resolves as an enum
    // member in this toolchain; ABS_SERVER compiles. User-facing name unchanged.
    ABS_SERVER,
}

/** Where a whole-book download goes when the user has not chosen per download. */
enum class DownloadDestination {
    ASK,
    DEVICE,
    SERVER,
    BOTH,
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
    /** Audiobookshelf connection (empty URL = not configured). */
    val absUrl: String = "",
    val absLibraryId: String = "",
    val absFolderId: String = "",
    val absWifiOnly: Boolean = false,
    val downloadDestination: DownloadDestination = DownloadDestination.ASK,
    val rememberDownloadDestination: Boolean = false,
) {
    companion object {
        const val DEFAULT_CACHE_LIMIT_BYTES = 2L * 1024 * 1024 * 1024 // 2 GB
    }
}