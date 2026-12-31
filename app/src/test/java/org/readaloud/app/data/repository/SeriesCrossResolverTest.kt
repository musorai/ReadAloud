// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.readaloud.app.data.local.prefs.SettingsRepositoryImpl
import org.readaloud.app.data.remote.akniga.AknigaCrypto
import org.readaloud.app.data.remote.akniga.AknigaHttpClient
import org.readaloud.app.data.remote.akniga.AknigaScraper
import org.readaloud.app.data.remote.knigavuhe.KnigavuheHttpClient
import org.readaloud.app.data.remote.knigavuhe.KnigavuheScraper
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.Follow
import org.readaloud.app.domain.model.FollowEntityType
import org.readaloud.app.domain.model.SeriesPartner
import org.readaloud.app.domain.repository.FollowRepository

/**
 * Cross-provider series resolution (Knigavuhe provider design 4, K3) against
 * RECORDED LIVE FIXTURES: the Химеролог cycle on Knigavuhe and the akniga
 * series page of the same name share their first author (Олег Сапфир /
 * Марк Альтергот vs "Сапфир Олег, Альтергот Марк") - the documented
 * comparison case. (F5.1 premise fix: the akniga side is a co-authored
 * cycle; the old parse's sidebar leak made it look like an anthology.)
 * The conservative rules decide; disabled sources are never probed; a
 * persisted partner short-circuits the network.
 */
class SeriesCrossResolverTest {

    private lateinit var server: MockWebServer
    private lateinit var resolver: SeriesCrossResolver
    private lateinit var followRepo: FakeFollowRepo
    private val requestedPaths = mutableListOf<String>()

    /** When set, akniga's series probe answers 500 (probe FAILURE, not a
     *  verified non-match - the resolver must tell the two apart). */
    private var failAkniga = false

    /** When set, akniga's series probe answers 404 (a VERIFIED non-match:
     *  the slug IS the name, and the site says there is no such series). */
    private var failAkniga404 = false

    private class FakeFollowRepo : FollowRepository {
        val state = MutableStateFlow<List<Follow>>(emptyList())
        val partnerCalls = mutableListOf<Triple<String, String, SeriesPartner?>>()
        override fun observeFollows(): Flow<List<Follow>> = state
        override fun observeFollows(type: FollowEntityType): Flow<List<Follow>> =
            state.map { list -> list.filter { it.type == type } }
        override suspend fun isFollowing(type: FollowEntityType, source: BookSource, externalId: String): Boolean = false
        override suspend fun follow(type: FollowEntityType, source: BookSource, externalId: String, displayName: String) {}
        override suspend fun unfollow(type: FollowEntityType, source: BookSource, externalId: String) {}
        override suspend fun setPartner(
            type: FollowEntityType,
            source: BookSource,
            externalId: String,
            partner: SeriesPartner?,
        ) {
            partnerCalls.add(Triple("${type.name}:${source.name}:$externalId", source.name, partner))
        }
    }

    @Before
    fun setup() {
        server = MockWebServer()
        requestedPaths.clear()
        server.start()
        val base = server.url("/").toString().trimEnd('/')
        val json = Json { ignoreUnknownKeys = true }
        followRepo = FakeFollowRepo()
        val settingsRepo = SettingsRepositoryImpl(
            object : androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences> {
                val store = MutableStateFlow<androidx.datastore.preferences.core.Preferences>(
                    androidx.datastore.preferences.core.mutablePreferencesOf(
                        androidx.datastore.preferences.core.stringPreferencesKey("enabled_sources") to "",
                    ),
                )
                override val data: Flow<androidx.datastore.preferences.core.Preferences> = store
                override suspend fun updateData(
                    block: suspend (androidx.datastore.preferences.core.Preferences) -> androidx.datastore.preferences.core.Preferences,
                ): androidx.datastore.preferences.core.Preferences {
                    val next = block(store.value)
                    store.value = next
                    return next
                }
            },
        )
        // Both scrapers point at the same MockWebServer; the dispatcher tells
        // the two providers' pages apart by path.
        val kvClient = KnigavuheHttpClient(base, OkHttpClient())
        val akClient = AknigaHttpClient(AknigaCrypto(), json, base, OkHttpClient())
        resolver = SeriesCrossResolver(
            knigavuheScraper = KnigavuheScraper(kvClient, json, base),
            aknigaScraper = AknigaScraper(akClient, json),
            followRepository = followRepo,
            settingsRepository = settingsRepo,
        )
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                requestedPaths.add(path)
                if (failAkniga && path.startsWith("/series/")) {
                    return MockResponse().setResponseCode(500)
                }
                if (failAkniga404 && path.startsWith("/series/") && !path.contains("khimerolog")) {
                    // Only the akniga PROBE (its path carries the Cyrillic
                    // name, never the knigavuhe slug) answers 404.
                    return MockResponse().setResponseCode(404)
                }
                val body = when {
                    // Knigavuhe's own series page (slug khimerolog).
                    path.contains("khimerolog") -> fixture("knigavuhe", "series_khimerolog.html")
                    // Knigavuhe search results (the akniga->KV probe direction).
                    path.startsWith("/search/") -> fixture("knigavuhe", "search_himerolog.html")
                    // akniga series page: the slug is the percent-encoded name.
                    path.startsWith("/series/") -> fixture("akniga", "series_himerolog.html")
                    else -> "" // 404-ish empty: any other probe finds nothing
                }
                return MockResponse()
                    .setBody(body)
                    .setHeader("Content-Type", "text/html; charset=utf-8")
            }
        }
    }

    @After
    fun teardown() {
        server.shutdown()
    }

    private fun fixture(dir: String, name: String) =
        File("src/test/fixtures/$dir/$name").readText()

    private fun kvFollow(name: String = "Химеролог", externalId: String = "khimerolog") =
        Follow(
            id = "SERIES:KNIGAVUHE:$externalId",
            type = FollowEntityType.SERIES,
            source = BookSource.KNIGAVUHE,
            externalId = externalId,
            displayName = name,
            followedAt = System.currentTimeMillis(),
        )

    @Test
    fun knigavuheFollowResolvesTheAknigaPartner() {
        // The documented comparison case (F5.1 premise fix): the akniga
        // Химеролог listing is a co-authored cycle ("Сапфир Олег, Альтергот
        // Марк" - one author string, several tokens), NOT the multi-author
        // anthology the old parse manufactured from sidebar leaks. The
        // Knigavuhe cycle shares its first author (Олег Сапфир / Марк
        // Альтергот) - a verified merge through the token-sharing branch.
        val partner = runBlocking { resolver.resolvePartner(kvFollow()) }
        assertTrue("partner resolved, got $partner", partner != null)
        assertEquals(BookSource.AKNINGA, partner!!.source)
        assertEquals("Химеролог", partner.name)
        // The positive result is persisted against the FOLLOW identity
        // (Knigavuhe side); the partner points at akniga.
        assertEquals(1, followRepo.partnerCalls.size)
        assertEquals(BookSource.KNIGAVUHE.name, followRepo.partnerCalls[0].second)
        assertEquals(BookSource.AKNINGA, followRepo.partnerCalls[0].third?.source)
    }

    @Test
    fun persistedPartnerShortCircuitsTheNetwork() {
        val follow = kvFollow().copy(
            partner = SeriesPartner(BookSource.AKNINGA, "Химеролог", "Химеролог", 1L),
        )
        val partner = runBlocking { resolver.resolvePartner(follow) }
        assertEquals("Химеролог", partner!!.name)
        assertTrue("no network for a persisted partner", requestedPaths.isEmpty())
        assertTrue(followRepo.partnerCalls.isEmpty())
    }

    @Test
    fun differentNameFindsNoPartner() {
        // "Плоский мир" has no akniga series page: the probe 404s and the
        // follow stays single-source (never a guessed partner).
        val partner = runBlocking { resolver.resolvePartner(kvFollow(name = "Плоский мир", externalId = "ploskijj-mir")) }
        assertNull(partner)
        assertTrue(followRepo.partnerCalls.isEmpty())
    }

    @Test
    fun disabledPartnerSourceIsNeverProbed() {
        // Design 3: a disabled source is never queried. With only Knigavuhe
        // enabled, the akniga probe must not leave the device.
        val settingsOnly = SettingsRepositoryImpl(
            object : androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences> {
                val store = MutableStateFlow<androidx.datastore.preferences.core.Preferences>(
                    androidx.datastore.preferences.core.mutablePreferencesOf(
                        androidx.datastore.preferences.core.stringPreferencesKey("enabled_sources") to "KNIGAVUHE",
                    ),
                )
                override val data: Flow<androidx.datastore.preferences.core.Preferences> = store
                override suspend fun updateData(
                    block: suspend (androidx.datastore.preferences.core.Preferences) -> androidx.datastore.preferences.core.Preferences,
                ): androidx.datastore.preferences.core.Preferences {
                    val next = block(store.value)
                    store.value = next
                    return next
                }
            },
        )
        val base = server.url("/").toString().trimEnd('/')
        val json = Json { ignoreUnknownKeys = true }
        val scopedResolver = SeriesCrossResolver(
            knigavuheScraper = KnigavuheScraper(KnigavuheHttpClient(base, OkHttpClient()), json, base),
            aknigaScraper = AknigaScraper(AknigaHttpClient(AknigaCrypto(), json, base, OkHttpClient()), json),
            followRepository = followRepo,
            settingsRepository = settingsOnly,
        )
        requestedPaths.clear()
        val partner = runBlocking { scopedResolver.resolvePartner(kvFollow()) }
        assertNull(partner)
        // Only the OWN listing was fetched; the akniga probe never left.
        assertTrue(requestedPaths.none { it.startsWith("/series/") && !it.contains("khimerolog") })
    }

    @Test
    fun aknigaFollowResolvesTheKnigavuheCycle() {
        // The reverse direction: an akniga series follow probes the
        // Knigavuhe search (which covers series names), verifies the candidate
        // page header and matches authors. KNIGAVUHE must be explicitly
        // enabled - it is opt-in (design 2), so the default settings would
        // correctly refuse the probe.
        val kvEnabled = resolverWithEnabledSources("KNIGAVUHE")
        val akFollow = Follow(
            id = "SERIES:AKNINGA:Химеролог",
            type = FollowEntityType.SERIES,
            source = BookSource.AKNINGA,
            externalId = "Химеролог",
            displayName = "Химеролог",
            followedAt = System.currentTimeMillis(),
        )
        val partner = runBlocking { kvEnabled.resolvePartner(akFollow) }
        assertTrue("partner resolved, got $partner", partner != null)
        assertEquals(BookSource.KNIGAVUHE, partner!!.source)
        assertEquals("khimerolog", partner.externalId)
        assertEquals("Химеролог", partner.name)
    }

    @Test
    fun aPersistedPartnerIsNotUsedWhenItsSourceIsDisabled() {
        // F8.5: the enablement gate covers the PERSISTED partner - a partner
        // on a source the user has since disabled is not used, and its
        // listing is never fetched.
        val follow = kvFollow().copy(
            partner = SeriesPartner(BookSource.AKNINGA, "Химеролог", "Химеролог", 1L),
        )
        val scoped = resolverWithEnabledSources("KNIGAVUHE")
        requestedPaths.clear()
        val partner = runBlocking { scoped.resolvePartner(follow) }
        assertNull(partner)
        assertTrue("a disabled partner source is never queried", requestedPaths.isEmpty())
        assertTrue(followRepo.partnerCalls.isEmpty())
    }

    @Test
    fun aFailedProbeIsNotCachedAsANonMatch() {
        // F8.8: only VERIFIED non-matches are cached. A failed probe (500)
        // leaves no verdict, so the next resolution retries the network and
        // can still resolve the partner.
        failAkniga = true
        assertNull(runBlocking { resolver.resolvePartner(kvFollow()) })
        val seriesCallsAfterFailure = requestedPaths.count { it.startsWith("/series/") }
        assertTrue(seriesCallsAfterFailure > 0)

        failAkniga = false
        val partner = runBlocking { resolver.resolvePartner(kvFollow()) }
        assertTrue("the retry re-probed and resolved, got $partner", partner != null)
        assertTrue(requestedPaths.count { it.startsWith("/series/") } > seriesCallsAfterFailure)
    }

    @Test
    fun anAkniga404IsAVerifiedNonMatchAndIsCached() {
        // F8.5 review round (minor 7): the akniga slug IS the name - a 404
        // page is the probe's "no such series" answer, a VERIFIED non-match,
        // not a failure. It is cached: the next resolution stays off the
        // network entirely (unlike the failure case, which retries). The own
        // listing still resolves (khimerolog); the probed name does not
        // exist on akniga.
        failAkniga404 = true
        assertNull(runBlocking { resolver.resolvePartner(kvFollow(name = "Несуществующая серия")) })
        assertTrue(requestedPaths.any { it.startsWith("/series/") })

        failAkniga404 = false
        requestedPaths.clear()
        assertNull(runBlocking { resolver.resolvePartner(kvFollow(name = "Несуществующая серия")) })
        assertTrue(
            "the verified non-match was cached: no fetch at all",
            requestedPaths.isEmpty(),
        )
    }

    /** A resolver over a settings store with the given enabled_sources value. */
    private fun resolverWithEnabledSources(enabled: String): SeriesCrossResolver {
        val settingsRepo = SettingsRepositoryImpl(
            object : androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences> {
                val store = MutableStateFlow<androidx.datastore.preferences.core.Preferences>(
                    androidx.datastore.preferences.core.mutablePreferencesOf(
                        androidx.datastore.preferences.core.stringPreferencesKey("enabled_sources") to enabled,
                    ),
                )
                override val data: Flow<androidx.datastore.preferences.core.Preferences> = store
                override suspend fun updateData(
                    block: suspend (androidx.datastore.preferences.core.Preferences) -> androidx.datastore.preferences.core.Preferences,
                ): androidx.datastore.preferences.core.Preferences {
                    val next = block(store.value)
                    store.value = next
                    return next
                }
            },
        )
        val base = server.url("/").toString().trimEnd('/')
        val json = Json { ignoreUnknownKeys = true }
        return SeriesCrossResolver(
            knigavuheScraper = KnigavuheScraper(KnigavuheHttpClient(base, OkHttpClient()), json, base),
            aknigaScraper = AknigaScraper(AknigaHttpClient(AknigaCrypto(), json, base, OkHttpClient()), json),
            followRepository = followRepo,
            settingsRepository = settingsRepo,
        )
    }
}