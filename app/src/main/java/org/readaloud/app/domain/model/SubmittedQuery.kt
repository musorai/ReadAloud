// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

/**
 * The submitted-query token (discovery design section 3). ONLY an explicit
 * user submission constructs one — [SearchViewModel.onSearchSubmitted] is the
 * single call site. Saved-search replay, internal navigation, follow lookups
 * and background workers keep the existing connected paths and never obtain
 * this token, so they can never silently expand to external providers.
 * External requests carry ONLY the submitted text and the chosen storefront.
 */
class SubmittedQueryToken private constructor(
    val text: String,
    val storefront: String,
    val providers: Set<ExternalProviderId> = ExternalProviderId.searchable,
) {
    fun restrictTo(enabled: Set<ExternalProviderId>) =
        SubmittedQueryToken(text, storefront, providers.intersect(enabled))

    companion object {
        /** The one construction route; the caller is the submit handler. */
        fun of(text: String, storefront: String): SubmittedQueryToken =
            SubmittedQueryToken(text.trim(), storefront)
    }
}
