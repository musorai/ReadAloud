// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.librofm

/**
 * The entitlement/DRM gate - one function family for every audio affordance
 * (LIBROFM provider design 7, the plan review's P8 fix: the rule previously
 * lived only in the copy path). The tier is recomputed on every detail load
 * (never cached as truth) and passed here as plain values.
 *
 * - `allowsSample`: the store's own anonymous sample plays unless the title
 *   is DRM-flagged (design 3: a DRM-flagged title gets NO inline audio at
 *   all - card + link-out only).
 * - `allowsOwnedAudio`: manifest fetch / download / play / copy all require
 *   an owned, non-DRM title. Copy additionally requires fully-downloaded
 *   (design 2.3), enforced at the four copy layers separately.
 */
object LibroFmEntitlement {

    /** The fresh detail tier, recomputed per load (never persisted). */
    data class Tier(
        val owned: Boolean,
        val forSale: Boolean,
        val requiresDrm: Boolean,
    )

    fun allowsSample(tier: Tier): Boolean = !tier.requiresDrm

    fun allowsOwnedAudio(tier: Tier): Boolean = tier.owned && !tier.requiresDrm
}
