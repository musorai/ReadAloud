// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

/**
 * Per-provider coverage of the external search stream (discovery design
 * section 3): independent of the connected per-source outcomes, with its own
 * continuation state and honest failure detail.
 */
enum class ExternalProviderStatus { NOT_QUERIED, PENDING, MATCHES, NO_MATCH, UNAVAILABLE }

data class ExternalProviderOutcome(
    val provider: ExternalProviderId,
    val status: ExternalProviderStatus,
    /** Honest detail for the coverage line ("timed out", "unavailable"). */
    val detail: String? = null,
)
