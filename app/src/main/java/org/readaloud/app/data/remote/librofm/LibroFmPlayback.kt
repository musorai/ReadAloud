// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.librofm

import java.io.File
import org.readaloud.app.domain.model.Chapter

/**
 * The playability predicate - the SINGLE source of truth for "can this
 * LIBRO_FM chapter play right now" (LIBROFM provider design 6/7; the plan
 * review's blocker fix). libro.fm has no remote per-chapter audio: a chapter
 * is playable iff its downloaded local file exists. Every consumer gates
 * through this function - detail play/download buttons, queue construction,
 * resume/restore, error-driven rebuilds, copy staging - so the empty
 * `audioUrl` sentinel can never reach the player and `chapterUri`'s remote
 * fallback is unreachable for this source.
 *
 * Other sources are unaffected (their callers keep their own semantics).
 */
object LibroFmPlayback {

    fun isPlayable(chapter: Chapter): Boolean {
        val path = chapter.localPath
        if (path.isNullOrBlank()) return false
        return File(path).let { it.exists() && it.length() > 0 }
    }
}
