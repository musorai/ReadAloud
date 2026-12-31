// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.detail

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.readaloud.app.data.remote.librofm.LibroFmEntitlement
import org.readaloud.app.data.remote.librofm.LibroFmPlayback
import org.readaloud.app.data.remote.litres.LitresPlayback
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.EntitlementPolicy

/** Full-book actions and a store preview are independent capabilities. */
data class DetailAudio(
    val playableIds: Set<String> = emptySet(),
    val canDownload: Boolean = false,
    val sampleUrl: String? = null,
)

/** Run off the UI thread. A Libro.fm manifest describes tracks even before any files exist. */
internal fun BookDetails.detailAudio(): DetailAudio {
    val source = book.source
    if (source == BookSource.LIBRO_FM) {
        val tier = LibroFmEntitlement.Tier(owned == true, forSale == true, requiresDrm == true)
        if (tier.requiresDrm) return DetailAudio()
        // Already downloaded files remain usable when the account is offline.
        val local = chapters.filter { LibroFmPlayback.isPlayable(it) }.mapTo(mutableSetOf()) { it.id }
        return DetailAudio(
            playableIds = local,
            canDownload = !fromCache && LibroFmEntitlement.allowsOwnedAudio(tier) &&
                chapters.isNotEmpty() && (local.size < chapters.size || tracksStale),
            sampleUrl = sampleUrl?.trim()?.takeIf {
                LibroFmEntitlement.allowsSample(tier) && it.toHttpUrlOrNull() != null
            },
        )
    }
    if (source == BookSource.YOUTUBE) {
        val playable = chapters.filter { !it.locked && (it.localPath != null || it.audioUrl.isNotBlank()) }
        return DetailAudio(
            playableIds = playable.mapTo(mutableSetOf()) { it.id },
            // Downloads are gated on fresh online details (progressive M4A verified at detail load).
            canDownload = !fromCache && playable.isNotEmpty() && playable.any { it.audioUrl.isNotBlank() },
        )
    }
    val remote = source != BookSource.LITRES || LitresPlayback.canPlayRemotely(litresEntitled == true)
    val playable = chapters.takeWhile { !it.locked }.filter { remote || LitresPlayback.canPlayLocally(it) }
    return DetailAudio(
        playableIds = playable.mapTo(mutableSetOf()) { it.id },
        // A Yandex capped preview remains streamable, but is never a full-book
        // download; cached session URLs cannot establish a fresh tier either.
        canDownload = remote && playable.isNotEmpty() &&
            playable.all(EntitlementPolicy::isDownloadEligible) &&
            (source != BookSource.YANDEX_BOOKS || !fromCache),
    )
}
