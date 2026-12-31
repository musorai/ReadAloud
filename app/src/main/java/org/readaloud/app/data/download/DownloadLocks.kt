// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.download

import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.sync.Mutex

/**
 * The per-book download lock (review remediation plan F4.4, finding H15):
 * pairs the download worker's FINALIZE section (isStopped check, rename and
 * the one-transaction row marking, plus the chain enqueue) with the deleters
 * - [DownloadRepositoryImpl.deleteDownload] and eviction take the same lock
 * around clearing the rows and removing the files.
 *
 * Without it the worker's isStopped check is check-then-act: a worker past
 * the check can mark rows downloaded after a delete cleared them and removed
 * the files, resurrecting download state. With it, either the worker's
 * section runs first (the delete then clears what it marked - end state
 * clean), or the delete runs first (the cancel that precedes its lock sets
 * isStopped for the running worker, whose finalize section then declines to
 * write). The check-then-act window is closed because the cancel happens
 * strictly before the deleter takes the lock.
 */
@Singleton
class DownloadLocks @Inject constructor() {

    private val locks = ConcurrentHashMap<String, Mutex>()

    /** The mutex of ONE book ("SOURCE:bookId" - ids are only unique per source). */
    fun forBook(bookId: String, source: String): Mutex =
        locks.computeIfAbsent("$source:$bookId") { Mutex() }
}
