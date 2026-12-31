// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.search

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.data.local.db.dao.ProviderObservationDao
import org.readaloud.app.data.local.db.entity.ProviderObservationEntity
import org.readaloud.app.data.repository.ExternalSearchEvent
import org.readaloud.app.data.repository.ExternalSearchOrchestrator
import org.readaloud.app.data.repository.RoomProviderObservationRepository
import org.readaloud.app.domain.model.ExternalListing
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.ExternalProviderStatus
import org.readaloud.app.domain.model.SubmittedQueryToken
import org.readaloud.app.testing.TestSettingsRepository

/**
 * The external-search state machine (discovery design section 3): the
 * disclosure gate, per-query scope chip, generation retirement, and the
 * global-switch flip — all against a scripted channel-backed stream, no
 * network.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ExternalSearchControllerTest {

    private fun listing(id: String, provider: ExternalProviderId = ExternalProviderId.AUDIBLE) = ExternalListing(
        provider = provider, storefront = "US", listingId = id,
        title = "T$id", author = "A", narrator = null, coverUrl = null,
        detailUrl = "https://example.invalid/$id", price = null, currency = null,
        rating = null, language = null,
    )

    private class FakeObservationDao : ProviderObservationDao {
        override suspend fun upsert(observation: ProviderObservationEntity) = Unit
        override suspend fun get(providerId: String, market: String, entityKind: String, entityId: String) = null
        override suspend fun getFreshPartition(providerId: String, market: String, entityKind: String, nowEpochMs: Long) =
            emptyList<ProviderObservationEntity>()
        override suspend fun purgeExpired(nowEpochMs: Long) = Unit
        override suspend fun purgeStaleMatcherVersions(matcherVersion: String) = Unit
    }

    private class Harness(val scope: TestScope) {
        val settings = TestSettingsRepository()
        val events = Channel<ExternalSearchEvent>(Channel.UNLIMITED)
        var streamStarted = 0
        val state = kotlinx.coroutines.flow.MutableStateFlow(SearchUiState())

        fun controller(deviceCountry: String = "US") = ExternalSearchController(
            scope = scope,
            state = state,
            orchestrator = ExternalSearchOrchestrator(
                providers = emptySet(),
                observations = RoomProviderObservationRepository(FakeObservationDao()) { 0L },
                json = kotlinx.serialization.json.Json,
            ),
            settingsRepository = settings,
            deviceCountry = { deviceCountry },
            stream = { _, _ ->
                streamStarted++
                events.receiveAsFlow()
            },
        )

        /** Queues one event for the (subscribed) collector to receive. */
        fun send(event: ExternalSearchEvent) {
            events.trySend(event)
        }
    }

    @Test
    fun firstSubmissionHoldsTheExternalCallForTheDisclosure() = runTest {
        val h = Harness(this)
        val controller = h.controller()

        controller.onSubmitted(token("dune"))
        advanceUntilIdle()

        // The disclosure is up and NO stream started (no request leaves).
        // (The harness orchestrator carries no providers, so the outcome list
        // is empty here; the disclosure gate is what this test pins.)
        assertTrue("state=${h.state.value.externalDisclosureVisible}", h.state.value.externalDisclosureVisible)
        assertEquals(0, h.streamStarted)
        assertTrue(h.state.value.externalListings.isEmpty())
    }

    @Test
    fun acceptStartsTheHeldSubmissionAndPersistsTheChoice() = runTest {
        val h = Harness(this)
        val controller = h.controller()
        controller.onSubmitted(token("dune"))
        advanceUntilIdle()

        controller.onDisclosureAccept()
        advanceUntilIdle()
        assertTrue("streamStarted=${h.streamStarted}", h.streamStarted >= 1)
        assertTrue("seen", h.settings.state.value.externalSearchDisclosureSeen)
        assertFalse("visible", h.state.value.externalDisclosureVisible)

        // A late offer lands in the live stream and is attributed.
        h.send(ExternalSearchEvent.ProviderMatches(ExternalProviderId.AUDIBLE, listOf(listing("A1"))))
        advanceUntilIdle()
        assertTrue(
            "listings=${h.state.value.externalListings}",
            h.state.value.externalListings.any { it.listingId == "A1" },
        )
        assertEquals(
            ExternalProviderStatus.MATCHES,
            h.state.value.externalOutcomes.first { it.provider == ExternalProviderId.AUDIBLE }.status,
        )
        // The live stream stays open; end the test's child jobs cleanly.
        h.scope.coroutineContext.cancelChildren()
    }

    @Test
    fun connectedOnlyChoiceTurnsTheGlobalSwitchOffWithoutAnyRequest() = runTest {
        val h = Harness(this)
        val controller = h.controller()
        controller.onSubmitted(token("dune"))
        advanceUntilIdle()

        controller.onDisclosureConnectedOnly()
        advanceUntilIdle()

        assertEquals(0, h.streamStarted)
        assertTrue(h.settings.state.value.externalSearchDisclosureSeen)
        assertFalse(h.settings.state.value.searchExternalServices)
        assertTrue(h.state.value.externalScopeConnectedOnly)
        assertTrue(h.state.value.externalListings.isEmpty())
    }

    @Test
    fun dismissalKeepsThisSubmissionConnectedOnlyAndTheDisclosureUnseen() = runTest {
        val h = Harness(this)
        val controller = h.controller()
        controller.onSubmitted(token("dune"))
        advanceUntilIdle()

        controller.onDisclosureDismiss()
        advanceUntilIdle()

        assertEquals(0, h.streamStarted)
        assertFalse(h.settings.state.value.externalSearchDisclosureSeen)
        assertFalse(h.state.value.externalDisclosureVisible)

        // The next submission re-offers the disclosure (no choice recorded).
        controller.onSubmitted(token("other query"))
        advanceUntilIdle()
        assertTrue(h.state.value.externalDisclosureVisible)
    }

    @Test
    fun switchOnWithoutDisclosureRunsImmediately() = runTest {
        val h = Harness(this)
        h.settings.state.update { it.copy(externalSearchDisclosureSeen = true) }
        val controller = h.controller()

        controller.onSubmitted(token("dune"))
        advanceUntilIdle()
        assertTrue("streamStarted=${h.streamStarted}", h.streamStarted >= 1)

        h.send(ExternalSearchEvent.ProviderNoMatch(ExternalProviderId.AUDIBLE))
        advanceUntilIdle()
        assertEquals(
            ExternalProviderStatus.NO_MATCH,
            h.state.value.externalOutcomes.first().status,
        )
        h.scope.coroutineContext.cancelChildren()
    }

    @Test
    fun retireDropsLateEmissionsAndClearsState() = runTest {
        val h = Harness(this)
        h.settings.state.update { it.copy(externalSearchDisclosureSeen = true) }
        val controller = h.controller()
        controller.onSubmitted(token("dune"))
        advanceUntilIdle()

        controller.retire()
        h.send(ExternalSearchEvent.ProviderMatches(ExternalProviderId.AUDIBLE, listOf(listing("LATE"))))
        advanceUntilIdle()

        assertTrue(h.state.value.externalListings.isEmpty())
        assertTrue(h.state.value.externalOutcomes.isEmpty())
    }

    @Test
    fun connectedOnlyChipCancelsAndAllSourcesRestores() = runTest {
        val h = Harness(this)
        h.settings.state.update { it.copy(externalSearchDisclosureSeen = true) }
        val controller = h.controller()
        controller.onSubmitted(token("dune"))
        advanceUntilIdle()
        h.send(ExternalSearchEvent.ProviderMatches(ExternalProviderId.AUDIBLE, listOf(listing("A1"))))
        advanceUntilIdle()
        assertTrue(
            "listings=${h.state.value.externalListings}",
            h.state.value.externalListings.any { it.listingId == "A1" },
        )

        controller.setConnectedOnly(true)
        advanceUntilIdle()
        assertTrue(h.state.value.externalListings.isEmpty())

        controller.onSubmitted(token("dune"))
        advanceUntilIdle()
        assertTrue(h.state.value.externalScopeConnectedOnly)
        assertEquals(1, h.streamStarted)
        controller.setConnectedOnly(false)
        advanceUntilIdle()
        // The restore re-runs the query (caches make it cheap in production);
        // the fixture replays the offer.
        h.send(ExternalSearchEvent.ProviderMatches(ExternalProviderId.AUDIBLE, listOf(listing("A1"))))
        advanceUntilIdle()
        assertTrue(
            "listings=${h.state.value.externalListings}",
            h.state.value.externalListings.any { it.listingId == "A1" },
        )
        h.scope.coroutineContext.cancelChildren()
    }

    @Test
    fun globalSwitchOffClearsTheExternalColumn() = runTest {
        val h = Harness(this)
        h.settings.state.update { it.copy(externalSearchDisclosureSeen = true) }
        val controller = h.controller()
        controller.onSubmitted(token("dune"))
        advanceUntilIdle()
        h.send(ExternalSearchEvent.ProviderMatches(ExternalProviderId.AUDIBLE, listOf(listing("A1"))))
        advanceUntilIdle()
        assertTrue(
            "listings=${h.state.value.externalListings}",
            h.state.value.externalListings.any { it.listingId == "A1" },
        )

        controller.onGlobalSwitchChanged(false)

        assertTrue(h.state.value.externalListings.isEmpty())
        assertTrue(h.state.value.externalOutcomes.isEmpty())
    }

    @Test
    fun autoStorefrontResolvesFromTheDeviceRegionWithLabeledFallback() {
        assertEquals("US", ExternalSearchController.resolveStorefront(
            org.readaloud.app.domain.model.AppSettings(discoveryStorefront = "AUTO"), "US",
        ))
        assertEquals("GB", ExternalSearchController.resolveStorefront(
            org.readaloud.app.domain.model.AppSettings(discoveryStorefront = "AUTO"), "GB",
        ))
        // Unsupported device region: the explicit fallback market.
        assertEquals("US", ExternalSearchController.resolveStorefront(
            org.readaloud.app.domain.model.AppSettings(discoveryStorefront = "AUTO"), "DE",
        ))
        // Manual override wins over the device region.
        assertEquals("GB", ExternalSearchController.resolveStorefront(
            org.readaloud.app.domain.model.AppSettings(discoveryStorefront = "GB"), "US",
        ))
        // The Russian market stays selectable (connected-only external scope).
        assertEquals("RU", ExternalSearchController.resolveStorefront(
            org.readaloud.app.domain.model.AppSettings(discoveryStorefront = "RU"), "US",
        ))
    }

    private fun token(text: String) = SubmittedQueryToken.of(text, "US")
}
