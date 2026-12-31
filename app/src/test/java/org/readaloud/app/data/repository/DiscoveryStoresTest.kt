// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.data.local.db.dao.ProviderObservationDao
import org.readaloud.app.data.local.db.dao.RecommendationFeedbackDao
import org.readaloud.app.data.local.db.entity.ProviderObservationEntity
import org.readaloud.app.data.local.db.entity.RecommendationFeedbackEventEntity
import org.readaloud.app.domain.repository.FeedbackTargetKind
import org.readaloud.app.domain.repository.ObservationKind
import org.readaloud.app.util.DiscoveryClock

/**
 * The discovery stores against in-memory DAOs and a controlled clock: TTLs,
 * expiry boundaries, idempotent legacy import, and undo-exactly-one are the
 * design's approved semantics (discovery design sections 2/8), verified here
 * without Room so they fail fast in the JVM suite.
 */
class DiscoveryStoresTest {

    private class ControlledClock(var now: Long = 1_700_000_000_000L) : DiscoveryClock {
        override fun nowEpochMs(): Long = now
        fun advance(ms: Long) {
            now += ms
        }
    }

    private class FakeFeedbackDao : RecommendationFeedbackDao {
        val rows = MutableStateFlow<List<RecommendationFeedbackEventEntity>>(emptyList())

        override suspend fun insert(event: RecommendationFeedbackEventEntity) {
            if (rows.value.none { it.id == event.id }) rows.value = rows.value + event
        }

        override suspend fun insertAll(events: List<RecommendationFeedbackEventEntity>) =
            events.forEach { insert(it) }

        override suspend fun deleteById(eventId: String) {
            rows.value = rows.value.filterNot { it.id == eventId }
        }

        override suspend fun all(): List<RecommendationFeedbackEventEntity> = rows.value

        override fun observeAll() = rows

        override suspend fun legacyRows(): List<RecommendationFeedbackEventEntity> =
            rows.value.filter { it.legacyImport }

        override suspend fun hasAnyRow(targetKey: String): Boolean =
            rows.value.any { it.targetKey == targetKey }

        override suspend fun hasLegacyRow(targetKey: String): Boolean =
            rows.value.any { it.targetKey == targetKey && it.legacyImport }

        override suspend fun deleteByKey(targetKey: String, targetKind: String) {
            rows.value = rows.value.filterNot { it.targetKey == targetKey && it.targetKind == targetKind }
        }
    }

    private class FakeObservationDao : ProviderObservationDao {
        val rows = mutableMapOf<String, ProviderObservationEntity>()

        private fun key(e: ProviderObservationEntity) = "${e.providerId}|${e.market}|${e.entityKind}|${e.entityId}"

        override suspend fun upsert(observation: ProviderObservationEntity) {
            rows[key(observation)] = observation
        }

        override suspend fun get(
            providerId: String,
            market: String,
            entityKind: String,
            entityId: String,
        ): ProviderObservationEntity? = rows.entries
            .firstOrNull { it.value.providerId == providerId && it.value.market == market && it.value.entityKind == entityKind && it.value.entityId == entityId }
            ?.value

        override suspend fun getFreshPartition(
            providerId: String,
            market: String,
            entityKind: String,
            nowEpochMs: Long,
        ): List<ProviderObservationEntity> = rows.values.filter {
            it.providerId == providerId && it.market == market &&
                it.entityKind == entityKind && it.expiresAt > nowEpochMs
        }

        override suspend fun purgeExpired(nowEpochMs: Long) {
            rows.entries.removeAll { it.value.expiresAt <= nowEpochMs }
        }

        override suspend fun purgeStaleMatcherVersions(matcherVersion: String) {
            rows.entries.removeAll { it.value.entityKind == "AMBIGUOUS" && it.value.matcherVersion != matcherVersion }
        }
    }

    // --- Feedback events (design section 2) ---

    @Test
    fun undoRemovesExactlyItsEvent() = runBlocking {
        val clock = ControlledClock()
        val repository = RoomRecommendationFeedbackRepository(FakeFeedbackDao(), clock)
        val first = repository.record(FeedbackTargetKind.WORK, "olp-work-1", "genre_scifi")
        val second = repository.record(FeedbackTargetKind.CONNECTED_RECORDING, "LIBRIVOX:42", null)

        repository.remove(first.id)

        val remaining = repository.all()
        assertEquals(listOf(second.id), remaining.map { it.id })
        assertEquals(FeedbackTargetKind.CONNECTED_RECORDING, remaining.single().targetKind)
    }

    @Test
    fun noReasonDismissalStoresNullGroup() = runBlocking {
        val repository = RoomRecommendationFeedbackRepository(FakeFeedbackDao(), ControlledClock())
        val event = repository.record(FeedbackTargetKind.EXTERNAL_LISTING, "AUDIBLE:US:B0001", null)
        assertNull(event.reasonGroupId)
    }

    @Test
    fun legacyImportIsIdempotentPerKey() = runBlocking {
        val repository = RoomRecommendationFeedbackRepository(FakeFeedbackDao(), ControlledClock())
        repository.importLegacy(listOf("AKNIGA:1", "KNIGAVUHE:2"))
        repository.importLegacy(listOf("AKNIGA:1", "KNIGAVUHE:2", "LIBRIVOX:3"))

        val keys = repository.suppressionKeys()
        assertEquals(setOf("AKNIGA:1", "KNIGAVUHE:2", "LIBRIVOX:3"), keys)
        val legacy = repository.all().filter { it.legacyImport }
        assertEquals(3, legacy.size)
        // Imported rows are recording-level suppressions with no taste penalty.
        assertTrue(legacy.all { it.reasonGroupId == null && it.targetKind == FeedbackTargetKind.CONNECTED_RECORDING })
    }

    // --- Observation cache (design section 8) ---

    @Test
    fun defaultTtlsMatchTheDesignLimits() {
        assertEquals(15L * 60 * 1000, RoomProviderObservationRepository.defaultTtlMs(ObservationKind.NO_MATCH))
        assertEquals(7L * 24 * 60 * 60 * 1000, RoomProviderObservationRepository.defaultTtlMs(ObservationKind.AMBIGUOUS))
        assertEquals(24L * 60 * 60 * 1000, RoomProviderObservationRepository.defaultTtlMs(ObservationKind.LISTING))
        assertEquals(24L * 60 * 60 * 1000, RoomProviderObservationRepository.defaultTtlMs(ObservationKind.CHART))
    }

    @Test
    fun freshRowServesInsideItsTtlAndExpiresAtTheBoundary() = runBlocking {
        val clock = ControlledClock()
        val dao = FakeObservationDao()
        val repository = RoomProviderObservationRepository(dao, clock)
        repository.put("AUDIBLE", "US", ObservationKind.NO_MATCH, "dune herbert", "{}")

        clock.advance(15L * 60 * 1000 - 1)
        assertNotNull(repository.fresh("AUDIBLE", "US", ObservationKind.NO_MATCH, "dune herbert"))

        clock.advance(1)
        assertNull(repository.fresh("AUDIBLE", "US", ObservationKind.NO_MATCH, "dune herbert"))
    }

    @Test
    fun matcherVersionBumpInvalidatesAmbiguousOutcomesImmediately() = runBlocking {
        val clock = ControlledClock()
        val dao = FakeObservationDao()
        val repository = RoomProviderObservationRepository(dao, clock)
        repository.put("APPLE_BOOKS", "US", ObservationKind.AMBIGUOUS, "the glass city:v2", "{}", matcherVersion = "mv-3")

        assertNotNull(repository.fresh("APPLE_BOOKS", "US", ObservationKind.AMBIGUOUS, "the glass city:v2"))

        repository.purgeExpired(currentMatcherVersion = "mv-4")

        assertNull(repository.fresh("APPLE_BOOKS", "US", ObservationKind.AMBIGUOUS, "the glass city:v2"))
    }

    @Test
    fun purgeExpiredKeepsFreshRowsAndDropsOnlyExpiredOnes() = runBlocking {
        val clock = ControlledClock()
        val dao = FakeObservationDao()
        val repository = RoomProviderObservationRepository(dao, clock)
        repository.put("LIBRO_FM", "US", ObservationKind.CHART, "bestsellers:2026-12", "[]")
        repository.put("LIBRO_FM", "US", ObservationKind.CHART, "bestsellers:2026-11", "[]", ttlMs = 1L)

        clock.advance(2)
        repository.purgeExpired(currentMatcherVersion = "mv-1")

        val fresh = repository.freshPartition("LIBRO_FM", "US", ObservationKind.CHART)
        assertEquals(listOf("bestsellers:2026-12"), fresh.map { it.entityId })
    }
}
