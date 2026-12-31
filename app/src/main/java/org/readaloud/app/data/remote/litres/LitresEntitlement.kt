// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.litres

/**
 * The Litres entitlement tier - one function family for every audio
 * affordance (LITRES_PROVIDER_DESIGN 3/6). The tier is recomputed on every
 * detail load from the fresh payload + live session state; it is never
 * cached as truth.
 *
 * Rev-2 scope note (plan LI1.5/LI4.1): the ANONYMOUS-determinable branches
 * land in LI1 - the DRM boundary, free books, for-sale/availability and the
 * trial. The purchased/active-subscription conjunction is K0-gated (LI0.4)
 * and lands with the session surface in LI4; until then [entitled] is false
 * for every book (the anonymous tier ships alone).
 *
 * - `hasTrial`: the store's own fragment exists (`preview_file_id`) - the
 *   ephemeral preview plays unless the book is DRM-flagged.
 * - `isDrm`: NO inline audio at all - card + link-out only (design 3).
 * - `entitled`: purchased or active subscription with a live session
 *   (LI4). Free books (`isFree`) are playable without purchase - the
 *   anonymous-audio delivery for free books is K0 (LI0.4); until pinned,
 *   free books render the trial tier honestly (the trial is always there).
 * - `forSale` (`availability == 1`): gates the buy row honestly - an
 *   unavailable book renders the "not currently available" state, never a
 *   purchase CTA.
 */
object LitresEntitlement {

    data class Tier(
        val entitled: Boolean = false,
        val isDrm: Boolean = false,
        val isFree: Boolean = false,
        val forSale: Boolean = true,
        val hasTrial: Boolean = false,
    )

    /** The store's own fragment plays unless the title is DRM-flagged. */
    fun allowsTrial(tier: Tier): Boolean = tier.hasTrial && !tier.isDrm

    /** Full chapter audio: entitled (LI4) or a free book once K0 pins its
     *  anonymous delivery. A DRM-flagged title never qualifies. */
    fun allowsFullAudio(tier: Tier): Boolean =
        !tier.isDrm && (tier.entitled || tier.isFree)

    /** The buy row shows only for purchasable books (availability == 1). */
    fun showsBuyRow(tier: Tier): Boolean =
        tier.forSale && !tier.isFree
}
