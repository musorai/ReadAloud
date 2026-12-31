// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

import kotlinx.serialization.Serializable

/**
 * Content eligibility for a new public-source collection (product doc section 8).
 * Free listening is not permission for every action: play, device download, and
 * copy-to-personal-server are recorded and gated separately. Unknown rights never
 * imply permission.
 *
 * The manifest is a reviewable committed asset (app/src/main/assets/
 * eligibility-manifest.json). An entry is usable only when it carries a
 * [verifiedAt] date and the specific [actions] flag is true; unverified or
 * action-less entries are excluded from discovery.
 */
@Serializable
data class EligibilityActions(
    val play: Boolean = false,
    val download: Boolean = false,
    val copyToServer: Boolean = false,
)

@Serializable
data class ApprovedCollection(
    val id: String,
    val source: String,
    val name: String = "",
    val evidenceUrl: String? = null,
    val evidenceQuote: String? = null,
    val license: String = "",
    val territory: String? = null,
    val attribution: String? = null,
    val actions: EligibilityActions = EligibilityActions(),
    val verifiedAt: String? = null,
    val notes: String? = null,
) {
    /** An entry is usable only with verification evidence and an explicit grant. */
    val isVerified: Boolean get() = !verifiedAt.isNullOrBlank()
}

@Serializable
data class EligibilityManifest(
    val manifestVersion: Int = 1,
    val generatedAt: String? = null,
    val collections: List<ApprovedCollection> = emptyList(),
)

object Eligibility {

    /**
     * Collections of [source] that are verified and allow playback. Unverified or
     * play-disabled entries are dropped, so an excluded entry never surfaces.
     */
    fun playableCollections(manifest: EligibilityManifest, source: BookSource): List<ApprovedCollection> =
        manifest.collections.filter {
            it.source == source.name && it.isVerified && it.actions.play
        }

    fun find(manifest: EligibilityManifest, source: BookSource, collectionId: String): ApprovedCollection? =
        manifest.collections.firstOrNull { it.source == source.name && it.id == collectionId && it.isVerified }

    fun canPlay(manifest: EligibilityManifest, source: BookSource, collectionId: String): Boolean =
        find(manifest, source, collectionId)?.actions?.play == true

    fun canDownload(manifest: EligibilityManifest, source: BookSource, collectionId: String): Boolean =
        find(manifest, source, collectionId)?.actions?.download == true

    fun canCopyToServer(manifest: EligibilityManifest, source: BookSource, collectionId: String): Boolean =
        find(manifest, source, collectionId)?.actions?.copyToServer == true
}