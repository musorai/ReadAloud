// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

/**
 * Typed discovery presentation identities and offer/rating/access models
 * (discovery design sections 4-5).
 *
 * Identity rules carried here:
 * - Individual recording identity stays `BookSource:id` for playback, progress,
 *   downloads, entitlement and existing links. External providers NEVER become
 *   playable [BookSource] entries — they are a separate presentation model.
 * - Work identity groups verified recordings across catalogues; a bare
 *   title/author match can generate candidates but never establishes a group
 *   on its own.
 * - An offer is a recording's provider action in one storefront or configured
 *   library, with its own checked time and optional price/currency.
 */

/** External (non-playable) catalogue providers, separate from [BookSource]. */
enum class ExternalProviderId(val displayName: String) {
    AUDIBLE("Audible"),
    APPLE_BOOKS("Apple Books"),
    GOODREADS("Goodreads");

    companion object {
        // Goodreads supplies a public list only. It must never receive a search.
        val searchable = setOf(AUDIBLE, APPLE_BOOKS)

        fun fromStored(value: String?): ExternalProviderId? =
            entries.firstOrNull { it.name == value }
    }
}

/**
 * The typed key a discovery card/route carries. Encoded into routes as
 * `kind:payload` strings and restored from local metadata or a bounded
 * refresh (design section 5).
 */
sealed interface DiscoveryItemKey {

    /** An existing in-app recording; playback identity is `source:id`. */
    data class ConnectedRecording(
        val source: BookSource,
        val recordingId: String,
    ) : DiscoveryItemKey

    /** A verified offer on an external service; never playable inline. */
    data class ExternalListing(
        val provider: ExternalProviderId,
        val storefront: String,
        val listingId: String,
    ) : DiscoveryItemKey

    /** A verified work grouping recordings from one or more catalogues. */
    data class VerifiedWork(
        val namespace: String,
        val workId: String,
    ) : DiscoveryItemKey
}

/** What a rating score describes (design section 5: keep source scales explicit). */
enum class RatingScope { RECORDING, WORK }

/**
 * One attributed rating as published by its provider. The display score stays
 * as published; ranking normalizes internally (discovery design section 2).
 * A missing [voteCount] can never influence ranking.
 */
data class AttributedRating(
    /** Display label of the contributing provider ("Audible", "Литрес", ...). */
    val provider: String,
    val score: Double,
    /** The provider's own scale maximum (published scale, e.g. 5 or 10). */
    val scale: Double,
    val voteCount: Int?,
    val scope: RatingScope,
    /** Dimension label when the provider splits scores ("overall", "performance"). */
    val dimension: String? = null,
)

/** Providers can use zero as the placeholder for an unrated title. */
fun AttributedRating.isPublished(): Boolean =
    scale.isFinite() && scale > 0 && score.isFinite() && score > 0 && score <= scale &&
        (voteCount == null || voteCount > 0)

/** Card/book access classification (design section 1). */
enum class AccessKind { FULL, PREVIEW, UNKNOWN, UNAVAILABLE }

/**
 * Best known access for a card. `Unknown` never renders as playable;
 * entitlements are re-verified on the existing detail/action paths.
 */
data class AccessEvidence(
    val kind: AccessKind,
    /** Honest detail for labels ("free window", "sample only", "DRM"). */
    val detail: String? = null,
)

/** What a verified offer lets the listener do (design section 5 actions). */
enum class OfferAction { PLAY, DOWNLOAD_TO_LISTEN, PREVIEW, OPEN_LISTING, BUY, LIBRARY_CHECK }

/**
 * One verified offer for a recording: provider action in one storefront or
 * configured library. A mirror or another store gives the same recording a
 * distinct offer. Prices require amount+currency+storefront+checked time and
 * are hidden when stale (discovery design section 5).
 */
data class Offer(
    val provider: String,
    /** Machine identity of the offering source: BookSource name or ExternalProviderId name. */
    val providerId: String,
    val external: Boolean,
    val action: OfferAction,
    /** Verified HTTPS URL for external actions; null for in-app actions. */
    val url: String? = null,
    val price: Double? = null,
    val currency: String? = null,
    val checkedAtEpochMs: Long? = null,
    val access: AccessEvidence = AccessEvidence(AccessKind.UNKNOWN),
    /** Recording language tag where useful for grouping narration variants. */
    val language: String? = null,
    val narrator: String? = null,
)
