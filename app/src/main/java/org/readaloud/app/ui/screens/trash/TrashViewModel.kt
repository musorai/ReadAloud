// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.trash

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.ContinueItem
import org.readaloud.app.domain.repository.PlaybackRepository
import org.readaloud.app.service.PlaybackSessionHolder
import javax.inject.Inject

/**
 * The trash (continue-listing removal design 2.2): removed books with their
 * saved position, LIVE progress (a removed book that is still playing keeps
 * updating), source/recording identity and removal time. Positions are per
 * recording, so two same-title recordings stay distinguishable.
 *
 * Permanent deletion (design 4.3, owner decision 6) is blocked for the book
 * the loaded SESSION holds - playing, paused or ended - because a resume, a
 * replay after natural end or a destroy re-save would resurrect a purged row.
 * Empty trash deletes every removed book except the session's and reports
 * what was kept. There is no undo for permanent deletion.
 */
@HiltViewModel
class TrashViewModel @Inject constructor(
    private val playbackRepository: PlaybackRepository,
    private val sessionHolder: PlaybackSessionHolder,
) : ViewModel() {

    /** The R0 join (observeTrashedContinue): titles, authors, live progress. */
    val items: StateFlow<List<ContinueItem>> =
        playbackRepository.observeTrashedContinue()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Restore returns the book to the continue list at the saved position. */
    fun restore(book: Book) {
        viewModelScope.launch { playbackRepository.restoreFromContinue(book.id, book.source) }
    }

    /**
     * Permanent deletion. Returns true when the deletion was BLOCKED because
     * the loaded session holds the book (the caller shows the message).
     */
    fun deletePermanently(book: Book): Boolean {
        if (isSessionHeld(book)) return true
        viewModelScope.launch { playbackRepository.permanentlyDelete(book.id, book.source) }
        return false
    }

    /**
     * Empty trash: deletes every removed book EXCEPT the session's and
     * returns the book that was kept (null when nothing was kept).
     */
    fun emptyTrash(): Book? {
        val kept = items.value.firstOrNull { isSessionHeld(it.book) }
        viewModelScope.launch {
            items.value
                .filterNot {
                    kept != null && it.book.id == kept.book.id && it.book.source == kept.book.source
                }
                .forEach { playbackRepository.permanentlyDelete(it.book.id, it.book.source) }
        }
        return kept?.book
    }

    /** The session-holds block (decision 6): the loaded queue's book. */
    fun isSessionHeld(book: Book): Boolean {
        val held = sessionHolder.current.value ?: return false
        return held.bookId == book.id && held.source == book.source
    }
}