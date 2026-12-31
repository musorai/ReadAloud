// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.librofm

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Outcome of the one-time session restore ([awaitReady]).
 */
sealed interface LibroFmSessionRestore {
    /** Token restored; the user is signed in. */
    data object Restored : LibroFmSessionRestore

    /** No stored session (or nothing restorable); the state stays SignedOut. */
    data object NoSession : LibroFmSessionRestore
}

/**
 * Restores the stored libro.fm session in ANY process (the
 * `AbsSessionBootstrap` pattern, plan L2.2): the application process, a
 * WorkManager worker process (the download/copy workers, L3) and the
 * repository's owned paths all call [awaitReady] before their first
 * session-dependent inspection - a background-started process cannot rely
 * on a settings screen having run (the review's cold-worker finding).
 *
 * The work runs once per process; later calls return the recorded outcome
 * immediately. Keystore work runs off the caller's dispatcher (minor 6).
 */
@Singleton
class LibroFmSessionBootstrap @Inject constructor(
    private val authManager: LibroFmAuthManager,
) {
    private var outcome: LibroFmSessionRestore? = null

    suspend fun awaitReady(): LibroFmSessionRestore {
        outcome?.let { return it }
        return withContext(Dispatchers.IO) {
            authManager.restore()
            if (authManager.state.value == LibroFmAuthManager.State.SignedIn) {
                LibroFmSessionRestore.Restored
            } else {
                LibroFmSessionRestore.NoSession
            }
        }.also { outcome = it }
    }

    /** Test hook: forget the recorded outcome so a fresh store restores again. */
    fun resetForTest() {
        outcome = null
    }
}
