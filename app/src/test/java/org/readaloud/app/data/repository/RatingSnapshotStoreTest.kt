// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import java.io.File
import java.time.Instant
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.domain.model.AttributedRating
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoveryMatcher
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.RANK_DETAIL
import org.readaloud.app.domain.model.RANK_POOL
import org.readaloud.app.domain.model.RANK_SNAPSHOT_DEFAULT
import org.readaloud.app.domain.model.RatingScope
import org.readaloud.app.domain.model.SourceRatingEntry
import org.readaloud.app.domain.model.formatEpochDateMedium
import org.readaloud.app.domain.model.isValidProviderRatingUrl
import org.readaloud.app.domain.repository.ObservationKind
import org.readaloud.app.domain.repository.ProviderObservation
import org.readaloud.app.domain.repository.ProviderObservationRepository
import org.readaloud.app.util.DiscoveryClock

class RatingSnapshotStoreTest {

    private class FakeProviderObservationRepository(
        private val nowMs: () -> Long,
    ) : ProviderObservationRepository {
        val rows = mutableListOf<ProviderObservation>()
        val purgeExpiredCalls = mutableListOf<String>()
        var putCalls: Int = 0
            private set

        override suspend fun put(
            providerId: String,
            market: String,
            kind: ObservationKind,
            entityId: String,
            payloadJson: String,
            matcherVersion: String?,
            ttlMs: Long?,
        ) {
            putCalls++
            val now = nowMs()
            rows.removeAll { it.sameKey(providerId, market, kind, entityId) }
            rows += ProviderObservation(
                providerId = providerId,
                market = market,
                kind = kind,
                entityId = entityId,
                payloadJson = payloadJson,
                observedAtEpochMs = now,
                expiresAtEpochMs = now + (ttlMs ?: DAY_MS),
                matcherVersion = matcherVersion,
            )
        }

        override suspend fun fresh(
            providerId: String,
            market: String,
            kind: ObservationKind,
            entityId: String,
        ): ProviderObservation? = rows.firstOrNull {
            it.sameKey(providerId, market, kind, entityId) && it.expiresAtEpochMs > nowMs()
        }

        override suspend fun freshPartition(
            providerId: String,
            market: String,
            kind: ObservationKind,
        ): List<ProviderObservation> = rows.filter {
            it.providerId == providerId && it.market == market && it.kind == kind &&
                it.expiresAtEpochMs > nowMs()
        }

        override suspend fun purgeExpired(currentMatcherVersion: String) {
            purgeExpiredCalls += currentMatcherVersion
            rows.removeAll { it.expiresAtEpochMs <= nowMs() }
        }

        private fun ProviderObservation.sameKey(
            providerId: String,
            market: String,
            kind: ObservationKind,
            entityId: String,
        ): Boolean = this.providerId == providerId && this.market == market &&
            this.kind == kind && this.entityId == entityId
    }

    private class Fixture(
        initialNowMs: Long = 1_700_000_000_000L,
    ) {
        var nowMs: Long = initialNowMs
        val json = Json { ignoreUnknownKeys = true }
        val repository = FakeProviderObservationRepository { nowMs }
        val store = RatingSnapshotStore(
            observations = repository,
            json = json,
            clock = DiscoveryClock { nowMs },
        )

        fun payloadJson(
            listingId: String,
            score: Double,
            observedAtEpochMs: Long = nowMs,
            providerId: String = ExternalProviderId.AUDIBLE.name,
            storefront: String = "US",
            scope: RatingScope = RatingScope.RECORDING,
            detailUrl: String? = null,
        ): String = json.encodeToString(
            RatingSnapshotPayload.serializer(),
            RatingSnapshotPayload(
                providerId = providerId,
                storefront = storefront,
                label = providerId,
                listingId = listingId,
                score = score,
                scope = scope.name,
                observedAtEpochMs = observedAtEpochMs,
                detailUrl = detailUrl,
            ),
        )

        fun observation(
            entityId: String,
            payloadJson: String,
            observedAtEpochMs: Long = nowMs,
            expiresAtEpochMs: Long = nowMs + DAY_MS,
            providerId: String = ExternalProviderId.AUDIBLE.name,
            market: String = "US",
            kind: ObservationKind = ObservationKind.RATING,
            matcherVersion: String? = null,
        ) = ProviderObservation(
            providerId = providerId,
            market = market,
            kind = kind,
            entityId = entityId,
            payloadJson = payloadJson,
            observedAtEpochMs = observedAtEpochMs,
            expiresAtEpochMs = expiresAtEpochMs,
            matcherVersion = matcherVersion,
        )
    }

    private fun entry(
        providerId: String = ExternalProviderId.AUDIBLE.name,
        storefront: String = "US",
        listingId: String? = "B00TEST",
        label: String = providerId,
        score: Double = 4.5,
        scale: Double = 5.0,
        voteCount: Int? = 100,
        scope: RatingScope = RatingScope.RECORDING,
        dimension: String? = null,
        title: String = "",
        author: String? = null,
        language: String? = null,
        source: BookSource? = null,
        workKey: String? = null,
        narrator: String? = null,
        detailUrl: String? = null,
        observedAtEpochMs: Long = 0L,
        rankFreshness: Int = RANK_SNAPSHOT_DEFAULT,
    ) = SourceRatingEntry(
        providerId = providerId,
        storefront = storefront,
        label = label,
        rating = AttributedRating(
            provider = label,
            score = score,
            scale = scale,
            voteCount = voteCount,
            scope = scope,
            dimension = dimension,
        ),
        title = title,
        author = author,
        language = language,
        source = source,
        workKey = workKey,
        detailUrl = detailUrl,
        narrator = narrator,
        listingId = listingId,
        observedAtEpochMs = observedAtEpochMs,
        rankFreshness = rankFreshness,
    )

    @Test
    fun saveFiltersUnpublishedAndMissingIdsWithoutTouchingChartRows() = runBlocking {
        val fixture = Fixture()
        val chart = fixture.observation(
            entityId = "RATING:B00TEST",
            payloadJson = "chart-retention-payload",
            kind = ObservationKind.CHART,
            matcherVersion = "chart-v1",
        )
        fixture.repository.rows += chart

        fixture.store.save(
            listOf(
                entry(listingId = null),
                entry(listingId = " "),
                entry(listingId = "zero-score", score = 0.0),
                entry(listingId = "zero-votes", voteCount = 0),
                entry(listingId = "goodreads", providerId = ExternalProviderId.GOODREADS.name),
                entry(listingId = "private", providerId = BookSource.ABS_SERVER.name),
                entry(listingId = "B00TEST"),
            ),
        )

        assertEquals(1, fixture.repository.putCalls)
        val stored = fixture.repository.rows.single { it.kind == ObservationKind.RATING }
        assertEquals("rec:B00TEST", stored.entityId)
        assertEquals(ExternalProviderId.AUDIBLE.name, stored.providerId)
        assertEquals("US", stored.market)
        assertNull(stored.matcherVersion)
        assertEquals(fixture.nowMs, stored.observedAtEpochMs)
        assertEquals(fixture.nowMs + DAY_MS, stored.expiresAtEpochMs)
        assertTrue(fixture.repository.rows.contains(chart))
        assertEquals("chart-retention-payload", chart.payloadJson)
    }

    @Test
    fun saveUsesVerifiedWorkKeyOrListingIdForWorkRows() = runBlocking {
        val fixture = Fixture()

        fixture.store.save(
            listOf(
                entry(listingId = "recording"),
                entry(listingId = "work-listing", scope = RatingScope.WORK, workKey = "work-42"),
                entry(listingId = "fallback-listing", scope = RatingScope.WORK, workKey = " "),
            ),
        )

        assertEquals(
            setOf("rec:recording", "work:work-42", "work:fallback-listing"),
            fixture.repository.rows.map { it.entityId }.toSet(),
        )
        assertTrue(fixture.repository.rows.all { it.kind == ObservationKind.RATING })
    }

    @Test
    fun saveSanitizesDetailUrlsWithoutDroppingValidRatings() = runBlocking {
        val fixture = Fixture()
        val validUrl = "https://www.audible.com/pd/B00VALID"
        fixture.store.save(
            listOf(
                entry(listingId = "evil", detailUrl = "https://evil.example/ratings"),
                entry(listingId = "valid", detailUrl = validUrl),
                entry(listingId = "http", detailUrl = "http://www.audible.com/pd/B00HTTP"),
            ),
        )

        val decoded = fixture.store.freshForProviders(
            mapOf(ExternalProviderId.AUDIBLE.name to setOf("US")),
        ).associateBy { it.listingId }
        assertEquals(3, decoded.size)
        assertNull(decoded.getValue("evil").detailUrl)
        assertEquals(validUrl, decoded.getValue("valid").detailUrl)
        assertNull(decoded.getValue("http").detailUrl)
        assertTrue(decoded.values.all { it.rating.score == 4.5 })
    }

    @Test
    fun freshForProvidersRoundTripsEveryPersistedRatingField() = runBlocking {
        val fixture = Fixture()
        val audible = entry(
            listingId = "B00ROUND",
            label = "Audible US",
            title = "Dune: The Audiobook",
            author = "Frank Herbert",
            language = "English",
            workKey = "dune-work",
            narrator = "Simon Vance",
            detailUrl = "https://www.audible.com/pd/B00ROUND",
            score = 4.8,
            scale = 5.0,
            voteCount = 1_368,
            dimension = "performance",
            observedAtEpochMs = fixture.nowMs - 1_000L,
            rankFreshness = RANK_POOL,
        )
        val litres = entry(
            providerId = BookSource.LITRES.name,
            storefront = "RU",
            listingId = "litres-42",
            label = "Litres",
            title = "Работа",
            author = "Автор",
            language = "ru",
            source = BookSource.LITRES,
            workKey = "litres-work-42",
            narrator = "Читатель",
            detailUrl = "https://www.litres.ru/book/litres-42/",
            score = 9.2,
            scale = 10.0,
            voteCount = 75,
            scope = RatingScope.WORK,
            dimension = "book",
            observedAtEpochMs = fixture.nowMs - 2_000L,
            rankFreshness = RANK_POOL,
        )

        fixture.store.save(listOf(audible, litres))
        val decoded = fixture.store.freshForProviders(
            mapOf(
                ExternalProviderId.AUDIBLE.name to setOf("US"),
                BookSource.LITRES.name to setOf("RU"),
            ),
        )

        assertEquals(setOf(audible, litres), decoded.toSet())
        assertEquals(2, decoded.size)
        assertEquals("work:litres-work-42", fixture.repository.rows.first {
            it.providerId == BookSource.LITRES.name
        }.entityId)
    }

    @Test
    fun saveSkipsLowerRankAndIdenticalRowsButAcceptsNewerEqualRank() = runBlocking {
        val fixture = Fixture()
        val detail = entry(
            listingId = "same",
            score = 4.8,
            voteCount = 100,
            rankFreshness = RANK_DETAIL,
            observedAtEpochMs = fixture.nowMs - 10_000L,
        )
        fixture.store.save(listOf(detail))
        assertEquals(1, fixture.repository.putCalls)

        val lowerRank = detail.copy(
            rating = detail.rating.copy(score = 4.9, voteCount = 1_000),
            rankFreshness = RANK_SNAPSHOT_DEFAULT,
            observedAtEpochMs = fixture.nowMs,
        )
        fixture.store.save(listOf(lowerRank))
        assertEquals(1, fixture.repository.putCalls)
        assertEquals(
            4.8,
            fixture.store.freshForProviders(audibleUs()).single().rating.score,
            0.0,
        )

        val newerDetail = lowerRank.copy(rankFreshness = RANK_DETAIL)
        fixture.store.save(listOf(newerDetail))
        assertEquals(2, fixture.repository.putCalls)
        assertEquals(
            4.9,
            fixture.store.freshForProviders(audibleUs()).single().rating.score,
            0.0,
        )

        fixture.store.save(listOf(newerDetail))
        assertEquals(2, fixture.repository.putCalls)

        val moreVotes = newerDetail.copy(
            rating = newerDetail.rating.copy(voteCount = 1_001),
        )
        fixture.store.save(listOf(moreVotes))
        assertEquals(3, fixture.repository.putCalls)
        fixture.store.save(listOf(newerDetail))
        assertEquals(3, fixture.repository.putCalls)
    }

    @Test
    fun corruptExistingPayloadDoesNotBlockAValidWrite() = runBlocking {
        val fixture = Fixture()
        fixture.repository.rows += fixture.observation(
            entityId = "rec:broken",
            payloadJson = "{bad json",
            observedAtEpochMs = fixture.nowMs - 1_000L,
        )

        fixture.store.save(listOf(entry(listingId = "broken", score = 4.7)))

        assertEquals(1, fixture.repository.putCalls)
        val restored = fixture.store.freshForProviders(audibleUs()).single()
        assertEquals(4.7, restored.rating.score, 0.0)
        assertEquals("broken", restored.listingId)
    }

    @Test
    fun freshForProvidersCapsNewestSliceBeforeDecodeAndSkipsCorruptRows() = runBlocking {
        val fixture = Fixture()
        repeat(305) { index ->
            val score = if (index < 5) 4.0 else 4.5
            val observedAt = fixture.nowMs - 100_000L + index
            fixture.repository.rows += fixture.observation(
                entityId = "rec:$index",
                payloadJson = fixture.payloadJson(
                    listingId = index.toString(),
                    score = score,
                    observedAtEpochMs = observedAt,
                ),
                observedAtEpochMs = observedAt,
            )
        }
        fixture.repository.rows += fixture.observation(
            entityId = "rec:corrupt",
            payloadJson = "{bad json",
            observedAtEpochMs = fixture.nowMs,
        )

        val decoded = fixture.store.freshForProviders(audibleUs())

        assertEquals(299, decoded.size)
        assertTrue(decoded.all { it.rating.score == 4.5 })
        assertTrue(decoded.none { it.listingId in (0..4).map(Int::toString) })
        assertEquals("304", decoded.first().listingId)
    }

    @Test
    fun freshForProvidersSanitizesRawPersistedUrlsAndInvalidRows() = runBlocking {
        val fixture = Fixture()
        fixture.repository.rows += fixture.observation(
            entityId = "rec:unsafe",
            payloadJson = fixture.payloadJson(
                listingId = "unsafe",
                score = 4.5,
                detailUrl = "https://evil.example/rating",
            ),
        )
        fixture.repository.rows += fixture.observation(
            entityId = "rec:bad-scope",
            payloadJson = fixture.payloadJson(listingId = "bad-scope", score = 4.8)
                .replace("\"scope\":\"RECORDING\"", "\"scope\":\"UNKNOWN\""),
        )

        val decoded = fixture.store.freshForProviders(audibleUs())

        assertEquals(1, decoded.size)
        assertEquals("unsafe", decoded.single().listingId)
        assertNull(decoded.single().detailUrl)
        assertEquals(4.5, decoded.single().rating.score, 0.0)
    }

    @Test
    fun savedSnapshotsExpireAtThe24HourBoundary() = runBlocking {
        val fixture = Fixture()
        fixture.store.save(listOf(entry()))

        fixture.nowMs += DAY_MS - 1L
        assertEquals(1, fixture.store.freshForProviders(audibleUs()).size)
        fixture.nowMs += 1L
        assertTrue(fixture.store.freshForProviders(audibleUs()).isEmpty())
    }

    @Test
    fun maybePurgeExpiredIsRateLimitedAndKeepsFreshRows() = runBlocking {
        val fixture = Fixture()
        fixture.store.save(listOf(entry(listingId = "fresh")))
        fixture.repository.rows += fixture.observation(
            entityId = "rec:expired",
            payloadJson = fixture.payloadJson(listingId = "expired", score = 4.1),
            observedAtEpochMs = fixture.nowMs - 2L * DAY_MS,
            expiresAtEpochMs = fixture.nowMs - 1L,
        )
        val freshChart = fixture.observation(
            entityId = "chart:fresh",
            payloadJson = "chart",
            kind = ObservationKind.CHART,
            matcherVersion = "other-matcher",
            expiresAtEpochMs = fixture.nowMs + 10L * DAY_MS,
        )
        fixture.repository.rows += freshChart

        fixture.store.maybePurgeExpired()
        assertEquals(listOf(DiscoveryMatcher.MATCHER_VERSION), fixture.repository.purgeExpiredCalls)
        assertEquals(listOf("fresh"), fixture.store.freshForProviders(audibleUs()).map { it.listingId })
        assertTrue(fixture.repository.rows.contains(freshChart))

        fixture.nowMs += 60L * 60L * 1000L
        fixture.store.maybePurgeExpired()
        assertEquals(1, fixture.repository.purgeExpiredCalls.size)
        assertEquals(listOf("fresh"), fixture.store.freshForProviders(audibleUs()).map { it.listingId })
        assertTrue(fixture.repository.rows.contains(freshChart))

        fixture.nowMs += 25L * 60L * 60L * 1000L
        fixture.store.save(listOf(entry(listingId = "newest")))
        fixture.store.maybePurgeExpired()
        assertEquals(2, fixture.repository.purgeExpiredCalls.size)
        assertEquals(DiscoveryMatcher.MATCHER_VERSION, fixture.repository.purgeExpiredCalls.last())
        assertEquals(listOf("newest"), fixture.store.freshForProviders(audibleUs()).map { it.listingId })
        assertTrue(fixture.repository.rows.contains(freshChart))
    }

    @Test
    fun providerRatingUrlsAllowOnlyTrustedHttpsProviderHosts() {
        val accepted = listOf(
            "AUDIBLE" to "https://audible.com/pd/B001",
            "AUDIBLE" to "https://www.audible.com/pd/B001",
            "AUDIBLE" to "https://www.audible.co.uk/pd/B001",
            "AUDIBLE" to "https://audible.co.uk/pd/B001",
            "APPLE_BOOKS" to "https://books.apple.com/us/book/id1",
            "LITRES" to "https://litres.ru/book/1/",
            "LITRES" to "https://www.litres.ru/book/1/",
            "AKNINGA" to "https://akniga.org/book/1",
            "AKNINGA" to "https://www.akniga.org/book/1",
            "KNIGAVUHE" to "https://knigavuhe.org/book/1",
            "KNIGAVUHE" to "https://www.knigavuhe.org/book/1",
            "GOODREADS" to "https://goodreads.com/book/1",
            "GOODREADS" to "https://www.goodreads.com/",
        )
        accepted.forEach { (providerId, url) ->
            assertTrue("$providerId should accept $url", isValidProviderRatingUrl(providerId, url))
        }

        val rejected = listOf(
            "AUDIBLE" to null,
            "AUDIBLE" to "not a url",
            "AUDIBLE" to "http://www.audible.com/pd/B001",
            "AUDIBLE" to "https://evil.example/pd/B001",
            "AUDIBLE" to "https://audible.com.evil.example/pd/B001",
            "AUDIBLE" to "https://notaudible.com/pd/B001",
            "AUDIBLE" to "https://user@www.audible.com/pd/B001",
            "AUDIBLE" to "https://user:secret@www.audible.com/pd/B001",
            "AUDIBLE" to "https://www.audible.com:444/pd/B001",
            "APPLE_BOOKS" to "https://www.books.apple.com/us/book/id1",
            "LITRES" to "https://litres.ru.evil.example/book/1/",
            "AKNINGA" to "https://evil-akniga.org/book/1",
            "KNIGAVUHE" to "https://knigavuhe.org.evil.example/book/1",
            "GOODREADS" to "https://api.goodreads.com/book/1",
            "ABS_SERVER" to "https://audible.com/pd/B001",
        )
        rejected.forEach { (providerId, url) ->
            assertFalse("$providerId should reject $url", isValidProviderRatingUrl(providerId, url))
        }
    }

    @Test
    fun formatEpochDateMediumUsesRequestedLocale() {
        val previousZone = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            val epochMs = Instant.parse("2026-12-20T12:00:00Z").toEpochMilli()
            assertEquals("Dec 20, 2026", formatEpochDateMedium(epochMs, Locale.US))
            assertEquals("20 дек. 2026 г.", formatEpochDateMedium(epochMs, Locale.forLanguageTag("ru")))
        } finally {
            TimeZone.setDefault(previousZone)
        }
    }

    @Test
    fun proguardKeepsTopLevelSnapshotPayloadAndSerializerDescriptors() {
        val rulesFile = listOf(File("proguard-rules.pro"), File("app/proguard-rules.pro"))
            .firstOrNull(File::isFile)
        val rules = rulesFile?.readText().orEmpty()
        assertTrue(
            "Missing RatingSnapshotPayload R8 keep rule",
            rules.contains(
                "-keep,includedescriptorclasses class " +
                    "org.readaloud.app.data.repository.RatingSnapshotPayload { *; }",
            ),
        )
    }

    private fun audibleUs() = mapOf(ExternalProviderId.AUDIBLE.name to setOf("US"))

    private companion object {
        const val DAY_MS = 24L * 60L * 60L * 1000L
    }
}
