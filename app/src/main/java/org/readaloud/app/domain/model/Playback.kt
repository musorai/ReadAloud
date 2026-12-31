// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

/** Last known resume point for a book, per IMPLEMENTATION_PLAN.md Task 1.1. */
data class PlaybackPosition(
    val bookId: String,
    val bookSource: BookSource,
    val chapterId: String,
    val positionMs: Long,
    val updatedAt: Long,
    /**
     * Removal mark (continue-listing removal design 4.1): non-null = the book
     * is in the trash (removed from the continue list, position kept). NULL =
     * active. Position saves NEVER write this field (preservation invariant);
     * only remove/restore do.
     */
    val removedAt: Long? = null,
)

/**
 * A book with a saved position, enriched for the Home "Continue listening" list.
 * [progressFraction] is null when chapter durations are unknown. [isFinished]
 * items are filtered out by the repository (position within the last 30s of the
 * final chapter, or near the end when the final chapter duration is unknown).
 */
data class ContinueItem(
    val book: Book,
    val position: PlaybackPosition,
    val chapterIndex: Int,
    val chapterCount: Int,
    val progressFraction: Float?,
    val isFinished: Boolean,
    /** Only known if every chapter from the resume point onward has a duration. */
    val remainingMs: Long? = null,
)

/** UI-facing playback state, observed from the playback service (Phase 3). */
sealed interface PlaybackState {
    data object Idle : PlaybackState

    data class Active(
        val bookId: String,
        val bookSource: BookSource,
        val chapterId: String,
        val chapterIndex: Int,
        val chapterCount: Int,
        val positionMs: Long,
        val durationMs: Long?,
        val isPlaying: Boolean,
        val speed: Float,
    ) : PlaybackState

    data class Error(
        val bookId: String?,
        val message: String,
        val recoverable: Boolean,
    ) : PlaybackState
}