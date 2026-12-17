package org.readaloud.app.ui.screens.discovery

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.readaloud.app.data.local.db.entity.BookEntity
import org.readaloud.app.domain.model.AccessKind
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoveryItemKey
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.ListeningCategory
import org.readaloud.app.testing.FakeBookDao
import org.readaloud.app.testing.FakeChapterDao
import org.readaloud.app.testing.TestSettingsRepository

/**
 * The shared book view's local restoration (discovery design section 5):
 * typed-key parsing, verified-work offer ordering (best CTA first), and the
 * external listing route with UNGROUPED unverified candidates.
 */
class DiscoveryBookViewModelTest {

    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun entity(id: String, source: String, workKey: String?) = BookEntity(
        id = id, source = source, title = "Dune", author = "Frank Herbert",
        genre = null, description = null, coverUrl = null, durationMs = null,
        workKey = workKey,
    )

    /** Observation rows are stored as the P2 adapter writes them. */
    private class ScriptedObservationRepo :
        org.readaloud.app.domain.repository.ProviderObservationRepository {
        var payload: String? = null
        override suspend fun put(
            providerId: String, market: String, kind: org.readaloud.app.domain.repository.ObservationKind,
            entityId: String, payloadJson: String, matcherVersion: String?, ttlMs: Long?,
        ) = Unit
        override suspend fun fresh(
            providerId: String, market: String, kind: org.readaloud.app.domain.repository.ObservationKind, entityId: String,
        ) = payload?.let {
            org.readaloud.app.domain.repository.ProviderObservation(
                providerId = providerId, market = market, kind = kind, entityId = entityId,
                payloadJson = it, observedAtEpochMs = 0L, expiresAtEpochMs = Long.MAX_VALUE,
            )
        }
        override suspend fun freshPartition(
            providerId: String, market: String, kind: org.readaloud.app.domain.repository.ObservationKind,
        ) = emptyList<org.readaloud.app.domain.repository.ProviderObservation>()
        override suspend fun purgeExpired(currentMatcherVersion: String) = Unit
    }

    private fun viewModel(
        routeKey: String,
        books: List<BookEntity>,
        payload: String? = null,
        settings: TestSettingsRepository = TestSettingsRepository(),
    ): DiscoveryBookViewModel {
        val dao = FakeBookDao()
        books.forEach { runBlocking { dao.insertOrIgnore(it) } }
        val observations = ScriptedObservationRepo().apply { this.payload = payload }
        return DiscoveryBookViewModel(
            bookDao = dao,
            chapterDao = FakeChapterDao(),
            observations = observations,
            settingsRepository = settings,
            savedStateHandle = androidx.lifecycle.SavedStateHandle(mapOf("key" to routeKey)),
        )
    }

    private fun runBlocking(block: suspend () -> Unit) = kotlinx.coroutines.runBlocking { block() }

    @Test
    fun keyParsingRoundTripsAllThreeIdentities() = runTest {
        val vm = viewModel("", emptyList())
        assertEquals(
            DiscoveryItemKey.VerifiedWork("ol", "OL123W"),
            vm.parseKey("work:ol:OL123W"),
        )
        assertEquals(
            DiscoveryItemKey.ConnectedRecording(BookSource.LIBRIVOX, "42"),
            vm.parseKey("rec:LIBRIVOX:42"),
        )
        assertEquals(
            DiscoveryItemKey.ExternalListing(ExternalProviderId.AUDIBLE, "US", "B0001"),
            vm.parseKey("ext:AUDIBLE:US:B0001"),
        )
        assertEquals(null, vm.parseKey("garbage"))
    }

    @Test
    fun verifiedWorkRestoresRecordingsAndSortsBestCtaFirst() = runTest {
        val vm = viewModel(
            "work:ol:OL123W",
            listOf(
                entity("lv1", BookSource.LIBRIVOX.name, "OL123W"),
                entity("yd1", BookSource.YANDEX_BOOKS.name, "OL123W"),
            ),
            settings = TestSettingsRepository(
                AppSettings(enabledSources = listOf(BookSource.LIBRIVOX.name, BookSource.YANDEX_BOOKS.name)),
            ),
        )
        testScheduler.advanceUntilIdle()

        val state = vm.state.value
        assertEquals("Dune", state.title)
        assertEquals(2, state.recordings.size)
        // Full access (LibriVox structural) sorts before the Yandex preview.
        assertTrue("first=${state.offers.firstOrNull()}", state.offers.first().offer.access.kind == AccessKind.FULL)
        assertTrue(state.offers.last().offer.access.kind == AccessKind.PREVIEW)
        assertFalse(state.missing)
    }

    @Test
    fun offersKeepSeparateRecordingIdsForNarratorsOnTheSameProvider() = runTest {
        val vm = viewModel(
            "work:ol:OL123W",
            listOf(
                entity("first", BookSource.LIBRIVOX.name, "OL123W").copy(narrator = "First reader"),
                entity("second", BookSource.LIBRIVOX.name, "OL123W").copy(narrator = "Second reader"),
            ),
        )
        testScheduler.advanceUntilIdle()

        assertEquals(
            mapOf("First reader" to "first", "Second reader" to "second"),
            vm.state.value.offers.associate { it.offer.narrator to it.recording.id },
        )
    }

    @Test
    fun settingsChangesReorderExistingEligibleOffers() = runTest {
        val settings = TestSettingsRepository(AppSettings(absUrl = "https://library.example"))
        val vm = viewModel(
            "work:ol:OL123W",
            listOf(
                entity("server", BookSource.ABS_SERVER.name, "OL123W"),
                entity("libri", BookSource.LIBRIVOX.name, "OL123W"),
                entity("archive", BookSource.INTERNET_ARCHIVE.name, "OL123W"),
            ),
            settings = settings,
        )
        testScheduler.advanceUntilIdle()
        assertEquals(listOf("server", "libri", "archive"), vm.state.value.offers.map { it.recording.id })

        settings.moveSourcePriority(ListeningCategory.FREE, null, -1)
        settings.moveSourcePriority(ListeningCategory.FREE, BookSource.INTERNET_ARCHIVE, -1)
        testScheduler.advanceUntilIdle()
        assertEquals(listOf("archive", "libri", "server"), vm.state.value.offers.map { it.recording.id })
    }

    @Test
    fun disabledAlternativeDisappearsFromAnAlreadyOpenBook() = runTest {
        val settings = TestSettingsRepository()
        val vm = viewModel(
            "rec:LIBRIVOX:first",
            listOf(
                entity("first", BookSource.LIBRIVOX.name, "OL123W"),
                entity("archive", BookSource.INTERNET_ARCHIVE.name, "OL123W"),
            ),
            settings = settings,
        )
        testScheduler.advanceUntilIdle()
        assertEquals(listOf("first", "archive"), vm.state.value.offers.map { it.recording.id })

        settings.setSourceEnabled(BookSource.INTERNET_ARCHIVE.name, enabled = false)
        testScheduler.advanceUntilIdle()
        assertEquals(listOf("first"), vm.state.value.offers.map { it.recording.id })

        settings.setSourceEnabled(BookSource.INTERNET_ARCHIVE.name, enabled = true)
        testScheduler.advanceUntilIdle()
        assertEquals(listOf("first", "archive"), vm.state.value.offers.map { it.recording.id })
    }

    @Test
    fun privateRecordingKeepsListeningOptionsInTheServerLibrary() = runTest {
        val viewModel = viewModel(
            "rec:ABS_SERVER:mine",
            listOf(
                entity("mine", BookSource.ABS_SERVER.name, "OL123W"),
                entity("another-server-copy", BookSource.ABS_SERVER.name, "OL123W"),
                entity("public-recording", BookSource.LIBRIVOX.name, "OL123W"),
            ),
            settings = TestSettingsRepository(AppSettings(absUrl = "https://library.example")),
        )
        testScheduler.advanceUntilIdle()

        assertEquals(
            setOf("mine", "another-server-copy"),
            viewModel.state.value.offers.map { it.recording.id }.toSet(),
        )
    }

    @Test
    fun externalListingRestoresFromTheRetainedObservationWithCandidates() = runTest {
        val payload = """{"title":"Dune","author":"Frank Herbert","detailUrl":"https://www.audible.com/pd/B0001"}"""
        val vm = viewModel(
            "ext:AUDIBLE:US:B0001",
            listOf(entity("lv1", BookSource.LIBRIVOX.name, null)),
            payload = payload,
        )
        testScheduler.advanceUntilIdle()

        val state = vm.state.value
        assertEquals("Dune", state.title)
        assertEquals("https://www.audible.com/pd/B0001", state.externalListing!!.detailUrl)
        // The LibriVox recording matches title+author: a CANDIDATE row,
        // ungrouped and unverified — never presented as the same work.
        assertEquals(listOf("lv1"), state.candidates.map { it.id })
        assertTrue(state.offers.isEmpty())
    }

    @Test
    fun missingObservationIsARetryableMiss() = runTest {
        val vm = viewModel("ext:APPLE_BOOKS:US:404", emptyList())
        testScheduler.advanceUntilIdle()
        assertTrue(vm.state.value.missing)
        vm.reload()
        testScheduler.advanceUntilIdle()
        assertTrue(vm.state.value.missing)
    }
}
