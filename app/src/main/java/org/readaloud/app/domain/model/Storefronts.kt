// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

/**
 * Marketplace storefront scope (discovery design settings table and section 6).
 * "AUTO" resolves from the device region; an unsupported region falls back to
 * a market that is EXPLICITLY labelled as fallback (never silently relabelled).
 * A manual override affects marketplace scope only.
 */
object Storefronts {

    /** Storefronts with verified external catalogue providers (P0 matrix). */
    val EXTERNAL_MARKETS = listOf("US", "GB")

    /** All selectable storefronts, including the connected-only Russian market. */
    val SELECTABLE = listOf("US", "GB", "RU")

    const val AUTO = "AUTO"

    /** The default fallback market, always stated as fallback in the UI. */
    const val FALLBACK = "US"

    /**
     * @param stored the `discoveryStorefront` setting ("AUTO" or a market code)
     * @param deviceCountry the device region (may be blank)
     */
    fun resolve(stored: String, deviceCountry: String): ResolvedStorefront {
        val explicit = stored.trim().uppercase()
        if (explicit != AUTO) {
            val code = if (explicit == "UK") "GB" else explicit
            if (code in SELECTABLE) return ResolvedStorefront(code, isFallback = false)
        }
        val region = deviceCountry.trim().uppercase()
        return if (region in SELECTABLE) {
            ResolvedStorefront(region, isFallback = false)
        } else {
            ResolvedStorefront(FALLBACK, isFallback = true)
        }
    }

    data class ResolvedStorefront(
        val code: String,
        /** True when the device region is unsupported and the fallback is labelled. */
        val isFallback: Boolean,
    )
}
