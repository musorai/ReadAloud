// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.search

import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope
import org.readaloud.app.data.repository.ExternalSearchEvent
import org.readaloud.app.data.repository.ExternalSearchOrchestrator
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.ExternalListing
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.ExternalProviderOutcome
import org.readaloud.app.domain.model.ExternalProviderStatus
import org.readaloud.app.domain.model.Storefronts
import org.readaloud.app.domain.model.SubmittedQueryToken
import org.readaloud.app.domain.repository.SettingsRepository

/**
 * The external search state machine (discovery design section 3). The
 * ViewModel owns one controller; every external network call goes through a
 * [SubmittedQueryToken] created by an explicit user submission.
 *
 * Disclosure rules (design settings table + section 3):
 * - The global switch (`searchExternalServices`) defaults ON but the FIRST
 *   eligible submission holds the external call until the inline notice is
 *   answered. Typing never triggers it; only submissions reach here.
 * - "Search external services" acknowledges and starts THIS submission.
 * - "Connected only" acknowledges, turns the GLOBAL switch off, and keeps
 *   connected results.
 * - Dismissing without a choice keeps this submission connected-only and the
 *   disclosure unseen (it re-offers on the next submission).
 * - A per-query scope chip (All sources / Connected only) cancels or skips
 *   the external stream for THAT query without touching the global switch.
 */
class ExternalSearchController(
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<SearchUiState>,
    private val orchestrator: ExternalSearchOrchestrator,
    private val settingsRepository: SettingsRepository,
    /** Device region for the AUTO storefront resolution (injected for tests). */
    private val deviceCountry: () -> String,
    /** Test seam: the orchestrator's stream. */
    private val stream: (SubmittedQueryToken, Long) -> Flow<ExternalSearchEvent> =
        { token, generation -> orchestrator.stream(token, generation) },
) {

    private var externalJob: Job? = null
    private var generation = 0L
    private var pendingToken: SubmittedQueryToken? = null
    private var activeToken: SubmittedQueryToken? = null

    /** Called from SearchViewModel.onSearchSubmitted ONLY (the token factory). */
    fun onSubmitted(token: SubmittedQueryToken) {
        retire(resetScope = false)
        if (state.value.externalScopeConnectedOnly) {
            activeToken = token
            return
        }
        val submitted = generation
        scope.launch {
            val settings = settingsRepository.settings.first()
            if (generation != submitted) return@launch
            when {
                !settings.searchExternalServices || settings.searchProviders.isEmpty() -> {
                    // Global switch off: external stays out of the query entirely.
                    applyOutcomes(token, notQueried = true)
                    state.update { it.copy(externalDisclosureVisible = false) }
                }
                !settings.externalSearchDisclosureSeen -> {
                    pendingToken = token
                    state.update {
                        it.copy(
                            externalDisclosureVisible = true,
                            externalOutcomes = orchestrator.initialOutcomes(token.storefront).filter { it.provider in settings.searchProviders },
                            externalListings = emptyList(),
                        )
                    }
                }
                else -> run(token, settings)
            }
        }
    }

    /** "Search external services": acknowledge and start the held submission. */
    fun onDisclosureAccept() {
        val token = pendingToken ?: return
        val accepted = generation
        scope.launch {
            settingsRepository.setExternalSearchDisclosureSeen(true)
            val settings = settingsRepository.settings.first()
            if (generation != accepted || token !== pendingToken) return@launch
            pendingToken = null
            state.update { it.copy(externalDisclosureVisible = false) }
            run(token, settings)
        }
    }

    /** "Connected only": acknowledge, turn the GLOBAL switch off, stay connected. */
    fun onDisclosureConnectedOnly() {
        scope.launch {
            settingsRepository.setExternalSearchDisclosureSeen(true)
            settingsRepository.setSearchExternalServices(false)
            pendingToken = null
            externalJob?.cancel()
            generation++
            state.update {
                it.copy(
                    externalDisclosureVisible = false,
                    externalListings = emptyList(),
                    externalOutcomes = emptyList(),
                    externalScopeConnectedOnly = true,
                )
            }
        }
    }

    /** Dismiss without a choice: this submission stays connected-only. */
    fun onDisclosureDismiss() {
        pendingToken = null
        state.update { it.copy(externalDisclosureVisible = false) }
    }

    /** The per-query scope chip: Connected only cancels; All sources restores. */
    fun setConnectedOnly(connectedOnly: Boolean) {
        state.update { it.copy(externalScopeConnectedOnly = connectedOnly) }
        if (connectedOnly) {
            externalJob?.cancel()
            generation++
            state.update {
                it.copy(
                    externalListings = emptyList(),
                    externalOutcomes = emptyList(),
                )
            }
        } else {
            activeToken?.let { token ->
                restart(token)
            }
        }
    }

    /** Partial failure retry: re-run the active query (caches make it cheap). */
    fun retryExternal() {
        val token = activeToken ?: return
        restart(token)
    }

    /**
     * A new query/facet/close replaces any external work: cancelled, dropped,
     * generation bumped. No external call here — retiring never queries.
     */
    fun retire(resetScope: Boolean = true) {
        pendingToken = null
        activeToken = null
        externalJob?.cancel()
        generation++
        state.update {
            it.copy(
                externalDisclosureVisible = false,
                externalListings = emptyList(),
                externalOutcomes = emptyList(),
                externalScopeConnectedOnly = !resetScope && it.externalScopeConnectedOnly,
            )
        }
    }

    /** The global switch turned OFF: remove query-specific results at once. */
    fun onGlobalSwitchChanged(enabled: Boolean) {
        if (!enabled) retire()
    }

    private fun restart(token: SubmittedQueryToken) {
        val expected = generation
        scope.launch {
            val settings = settingsRepository.settings.first()
            if (expected == generation && activeToken === token) run(token, settings)
        }
    }

    private fun run(token: SubmittedQueryToken, settings: AppSettings) {
        if (!settings.searchExternalServices || settings.searchProviders.isEmpty() ||
            !settings.externalSearchDisclosureSeen || state.value.externalScopeConnectedOnly
        ) return
        activeToken = token
        externalJob?.cancel()
        val currentGeneration = ++generation
        state.update {
            it.copy(
                externalListings = emptyList(),
                externalOutcomes = orchestrator.initialOutcomes(token.storefront).filter { it.provider in settings.searchProviders },
            )
        }
        externalJob = scope.launch {
            stream(token.restrictTo(settings.searchProviders), currentGeneration).collect { event ->
                // Generation guard: a stale emission never lands.
                if (generation != currentGeneration) return@collect
                when (event) {
                    is ExternalSearchEvent.ProviderPending ->
                        state.update { s ->
                            s.copy(externalOutcomes = s.externalOutcomes.merge(event.provider, ExternalProviderStatus.PENDING))
                        }
                    is ExternalSearchEvent.ProviderMatches ->
                        state.update { s ->
                            s.copy(
                                externalListings = mergeListings(s.externalListings, event.listings),
                                externalOutcomes = s.externalOutcomes.merge(event.provider, ExternalProviderStatus.MATCHES),
                            )
                        }
                    is ExternalSearchEvent.ProviderNoMatch ->
                        state.update { s ->
                            s.copy(externalOutcomes = s.externalOutcomes.merge(event.provider, ExternalProviderStatus.NO_MATCH))
                        }
                    is ExternalSearchEvent.ProviderUnavailable ->
                        state.update { s ->
                            s.copy(
                                externalOutcomes = s.externalOutcomes.merge(
                                    event.provider, ExternalProviderStatus.UNAVAILABLE, event.detail,
                                ),
                            )
                        }
                }
            }
        }
    }

    private fun applyOutcomes(token: SubmittedQueryToken, notQueried: Boolean) {
        activeToken = token
        state.update {
            it.copy(
                externalOutcomes = if (notQueried) {
                    orchestrator.initialOutcomes(token.storefront)
                        .map { o -> o.copy(status = ExternalProviderStatus.NOT_QUERIED) }
                } else {
                    emptyList()
                },
            )
        }
    }

    /** Streamed listings merge by (provider, storefront, listingId); late offers append. */
    private fun mergeListings(previous: List<ExternalListing>, next: List<ExternalListing>): List<ExternalListing> {
        val seen = previous.map { it.provider to it.listingId }.toMutableSet()
        return previous + next.filter { (it.provider to it.listingId) !in seen }
    }

    private fun List<ExternalProviderOutcome>.merge(
        provider: ExternalProviderId,
        status: ExternalProviderStatus,
        detail: String? = null,
    ): List<ExternalProviderOutcome> {
        val idx = indexOfFirst { it.provider == provider }
        val next = ExternalProviderOutcome(provider, status, detail)
        return if (idx == -1) this + next else toMutableList().also { it[idx] = next }
    }

    companion object {
        /** The storefront a submitted query resolves to. */
        fun resolveStorefront(settings: AppSettings, deviceCountry: String): String =
            Storefronts.resolve(settings.discoveryStorefront, deviceCountry).code
    }
}
