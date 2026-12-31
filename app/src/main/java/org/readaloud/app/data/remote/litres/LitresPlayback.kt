// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.litres

import java.io.File
import org.readaloud.app.domain.model.Chapter

/**
 * The playability predicate - the SINGLE source of truth for "can this
 * LITRES chapter play right now" (LITRES_PROVIDER_DESIGN 3/6; the design
 * review's blocker-1 fix). Litres rows persist across entitlement changes
 * (durable offline ownership, decision 2.5), so the predicate is
 * transition-safe by construction:
 *
 * - [canPlayLocally]: a downloaded chapter whose file still exists plays
 *   with NO session and NO entitlement check - the player never consults
 *   sessions (decision 2.5).
 * - [canPlayRemotely]: streaming requires the FRESH tier of the current
 *   detail load - never a cached or persisted entitlement.
 * - [canDownload]: enqueue, per-chapter and retry all require the fresh
 *   tier; the download worker re-asserts before its first request (LI5.2).
 *
 * Consumers (each a named task in the plan): detail Play/Resume/Download
 * buttons (LI4.4), `PlaybackService` queue construction and the error-driven
 * rebuild (LI5.1), resume/restore (LI5.1), the download repository entry
 * points (LI5.2), and copy staging (LI5.4).
 *
 * Other sources are unaffected (their callers keep their own semantics).
 */
object LitresPlayback {

    fun canPlayLocally(chapter: Chapter): Boolean {
        val path = chapter.localPath
        if (path.isNullOrBlank()) return false
        return File(path).let { it.exists() && it.length() > 0 }
    }

    fun canPlayRemotely(entitledNow: Boolean): Boolean = entitledNow

    fun canDownload(entitledNow: Boolean): Boolean = entitledNow
}
