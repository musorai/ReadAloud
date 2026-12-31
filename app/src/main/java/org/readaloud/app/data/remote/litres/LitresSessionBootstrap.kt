// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.litres

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Outcome of the one-time session restore ([awaitReady]). */
sealed interface LitresSessionRestore {
    /** Session restored; the user is signed in. */
    data object Restored : LitresSessionRestore

    /** No stored session (or nothing restorable); the state stays SignedOut. */
    data object NoSession : LitresSessionRestore
}

/**
 * Restores the stored Litres session in ANY process (the
 * `AbsSessionBootstrap` mutex/one-shot structure - the stronger precedent,
 * plan review note): the application process, a WorkManager worker process
 * (the download/copy workers, LI5) and the repository's entitled paths all
 * call [awaitReady] before their first session-dependent inspection - a
 * background-started process cannot rely on a settings screen having run.
 *
 * The work runs once per process; later calls return the recorded outcome
 * immediately. Keystore work runs off the caller's dispatcher.
 */
@Singleton
class LitresSessionBootstrap @Inject constructor(
    private val authManager: LitresAuthManager,
) {
    private var outcome: LitresSessionRestore? = null

    suspend fun awaitReady(): LitresSessionRestore {
        outcome?.let { return it }
        return withContext(Dispatchers.IO) {
            authManager.restore()
            if (authManager.state.value == LitresAuthManager.State.SignedIn) {
                LitresSessionRestore.Restored
            } else {
                LitresSessionRestore.NoSession
            }
        }.also { outcome = it }
    }

    /** Test hook: forget the recorded outcome so a fresh store restores again. */
    fun resetForTest() {
        outcome = null
    }
}
