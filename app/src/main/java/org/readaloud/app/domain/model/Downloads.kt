package org.readaloud.app.domain.model

/** Per-chapter download progress, reported by the WorkManager worker chain (Task 4.1). */
sealed interface DownloadState {
    data object Queued : DownloadState
    data class Downloading(val chapterId: String, val fraction: Float) : DownloadState
    data object Completed : DownloadState
    data class Failed(val chapterId: String, val message: String) : DownloadState
}

data class DownloadedBook(
    val book: Book,
    val downloadedChapters: Int,
    val totalChapters: Int,
    val sizeBytes: Long,
    val isPinned: Boolean,
)

data class CacheStats(
    val usedBytes: Long,
    val limitBytes: Long,
    val bookCount: Int,
)