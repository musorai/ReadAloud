// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.service

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.readaloud.app.domain.model.BookSource
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The playback error the SERVICE classified and published (review remediation
 * plan F2.3, decision D7). The service pauses/rebuilds/skips and records the
 * outcome here; [PlayerViewModel] and [MiniPlayerViewModel] observe [error]
 * and show a banner with Retry. Cleared by the service as soon as playback
 * progresses again, and by a Retry action.
 *
 * A singleton like [PlaybackSessionHolder], for the same reason: the service
 * outlives test components, so the instance must be pinned for the test graph
 * (FakeRepositoryModule) and reset between tests.
 */
@Singleton
class PlaybackErrorHolder @Inject constructor() {

    /** D7 error classes, mapped to localized banner strings in the UI. */
    enum class Kind { NETWORK, AUTH, SERVER, CONTENT, NO_AUDIO, GENERIC }

    data class PlaybackError(
        val bookId: String?,
        val source: BookSource?,
        val kind: Kind,
        /** Retry is offered whenever the position survived (kept by the pause). */
        val canRetry: Boolean,
        val at: Long,
    )

    private val _error = MutableStateFlow<PlaybackError?>(null)
    val error: StateFlow<PlaybackError?> = _error.asStateFlow()

    /** Called by PlaybackService when an error is classified. */
    fun publish(error: PlaybackError) {
        _error.value = error
    }

    /** Called by the service on recovery (playback progressing) and by Retry actions. */
    fun clear() {
        _error.value = null
    }
}
