// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

/**
 * Pure entitlement decisions shared by detail, download and copy boundaries.
 * Session restoration, fresh provider loads and local-file checks stay with the
 * caller; this policy never turns cached or preview metadata into full access.
 */
object EntitlementPolicy {
    /** Locked rows and Yandex's capped fullDurationMs previews are never downloadable. */
    fun isDownloadEligible(chapter: Chapter): Boolean =
        !chapter.locked && chapter.fullDurationMs == null

    /** Yandex full-book access requires a live sign-in and only complete tracks. */
    fun yandexEntitled(signedIn: Boolean, chapters: List<Chapter>): Boolean =
        signedIn && chapters.isNotEmpty() && chapters.all(::isDownloadEligible)

    /** Litres full audio requires the fresh entitled, non-DRM tier. */
    fun litresFullAudioAllowed(details: BookDetails): Boolean =
        details.litresEntitled == true && details.litresIsDrm != true

    /**
     * The single source-specific copy gate. [signedIn] is the current provider
     * session state; [libroFmPlayable] is the provider's local-file predicate.
     */
    fun copyAllowed(
        details: BookDetails?,
        signedIn: Boolean,
        youtubeCopyEnabled: Boolean,
        libroFmPlayable: (Chapter) -> Boolean,
    ): Boolean {
        details ?: return false
        return when (details.book.source) {
            BookSource.YANDEX_BOOKS -> yandexEntitled(signedIn, details.chapters)
            BookSource.LIBRO_FM -> signedIn && details.owned == true && details.requiresDrm != true &&
                details.chapters.isNotEmpty() && details.chapters.all(libroFmPlayable)
            BookSource.LITRES -> signedIn && litresFullAudioAllowed(details)
            BookSource.YOUTUBE -> youtubeCopyEnabled && details.chapters.isNotEmpty()
            else -> true
        }
    }

    /** BOTH may chain a copy only when the same gate as a direct copy passes. */
    fun copyAfter(destination: DownloadDestination, copyAllowed: Boolean): Boolean =
        destination == DownloadDestination.BOTH && copyAllowed

    /** Marker rows poll the server scan and never enter another upload. */
    fun isPollOnly(status: CopyStatus?): Boolean =
        status == CopyStatus.UPLOAD_SENT || status == CopyStatus.FAILED_PENDING_SCAN
}
