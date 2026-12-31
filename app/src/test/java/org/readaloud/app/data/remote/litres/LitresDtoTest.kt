// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.litres

import java.io.File
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.data.local.prefs.JvmSecretCipher
import org.readaloud.app.data.local.prefs.SecureSecretStore
import org.readaloud.app.data.local.prefs.SecretKey
import org.readaloud.app.data.remote.litres.dto.LitresArt
import org.readaloud.app.data.remote.litres.dto.LitresEnvelope
import org.readaloud.app.data.remote.litres.dto.LitresFileGroup
import org.readaloud.app.data.remote.litres.dto.LitresReview

/**
 * The DTO shapes pinned against the LI0 LIVE FIXTURES
 * (`app/src/test/fixtures/litres/`, verbatim API bodies): the decode must
 * survive catalogue drift (unknown fields ignored) and every field the
 * mappers rely on must come out with the LI0-recorded values.
 */
class LitresDtoTest {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private fun fixture(name: String) = File("src/test/fixtures/litres/$name").readText()

    private fun envelope(name: String) =
        json.decodeFromString(LitresEnvelope.serializer(), fixture(name))

    /** Search/list payloads: `payload.data` is the ART ARRAY. */
    private fun artsOf(name: String): Pair<List<LitresArt>, String?> {
        val env = envelope(name)
        val arts = json.decodeFromString(
            ListSerializer(LitresArt.serializer()),
            env.payload!!.data.toString(),
        )
        return arts to env.payload.pagination?.nextPage
    }

    /** Detail payloads: `payload.data` is a single art OBJECT. */
    private fun artOf(name: String): LitresArt {
        val env = envelope(name)
        return json.decodeFromString(LitresArt.serializer(), env.payload!!.data.toString())
    }

    /** `files/grouped`: `payload.data` is the GROUP ARRAY. */
    private fun groupsOf(name: String): List<LitresFileGroup> {
        val env = envelope(name)
        return json.decodeFromString(
            ListSerializer(LitresFileGroup.serializer()),
            env.payload!!.data.toString(),
        )
    }

    /** Reviews: `payload.data` is the REVIEW ARRAY. */
    private fun reviewsOf(name: String): List<LitresReview> {
        val env = envelope(name)
        return json.decodeFromString(
            ListSerializer(LitresReview.serializer()),
            env.payload!!.data.toString(),
        )
    }

    private fun litresApi(): LitresApi {
        val client = LitresHttpClient(
            LitresCookieStore(SecureSecretStore(org.readaloud.app.testing.InMemoryPreferencesDataStore(), JvmSecretCipher())),
        )
        return LitresApi(httpClient = client, json = json)
            .also { it.useTestBaseUrl("https://api.litres.ru") }
    }

    @Test
    fun searchPageDecodesAndCarriesTheContaminationFilterInputs() {
        val (pageData, next) = artsOf("search_offset0.json")
        assertEquals(10, pageData.size)
        // Text editions contaminate types=1 (LI0): the repository filters
        // art_type == 1 client-side.
        assertTrue(pageData.any { it.artType == 0 })
        assertTrue(pageData.any { it.artType == 1 })
        assertTrue(next!!.startsWith("/api/arts?"))
        assertTrue(next.contains("offset=10"))
        // The cursor rule: /api is an alias for /foundation/api on the same
        // origin (LI0: the literal /api path 404s).
        val api = litresApi()
        assertEquals(
            "https://api.litres.ru/foundation/api" + next.removePrefix("/api"),
            api.resolveCursor(next),
        )
        assertNull(api.resolveCursor(null))
        // Absolute URLs and foreign-origin paths are refused (never fetched).
        assertNull(api.resolveCursor("https://evil.example/api/arts?x=1"))
        assertNull(api.resolveCursor("/foundation/api/arts"))
    }

    @Test
    fun trialBookMetadataDecodesWithTheMappedValues() {
        val art = artOf("meta_trial_book.json")
        assertEquals(54990486L, art.id)
        assertEquals("Пациент особой клиники", art.title)
        assertEquals(1, art.artType)
        assertEquals(false, art.isFree)
        assertEquals(false, art.isDrm)
        assertEquals(1, art.availability)
        assertTrue(art.previewFileId != null) // the trial exists
        assertEquals("ru", art.languageCode)
        assertEquals(4.3, art.rating?.ratedAvg!!, 0.001)
        assertEquals(258, art.rating!!.ratedTotalCount)
        assertTrue(art.reviewsCount!! > 0)
        assertTrue(art.persons.any { it.role == "author" && it.fullName == "Себастьян Фитцек" })
        assertTrue(art.persons.any { it.role == "reader" && it.fullName == "Windman" })
        val series = art.series.single()
        assertEquals("Иностранный детектив", series.name)
        assertNull(series.artOrder) // honest null position (LI0)
        assertTrue(art.prices!!.finalPrice!! > 0)
        assertTrue(art.htmlAnnotation!!.isNotBlank())
        // The aggregate duration field is DETAIL-only (LI0: cards lack it).
        assertEquals(47866L, art.additionalInfo?.currentPagesOrSeconds)
    }

    @Test
    fun drmDraftDecodesWithThePolicyFlag() {
        assertTrue(artOf("meta_drm_draft.json").isDrm == true) // the policy boundary
    }

    @Test
    fun noSeriesCardDriftsToASeriesOnDetail() {
        // LI0 card/detail drift (a recorded finding, fixtures README):
        // 75090982's SEARCH card carried `series: []` while its DETAIL
        // payload carries a full series block. Cards and details disagree;
        // the mapper never invents series identity on a card.
        val art = artOf("meta_no_series.json")
        assertTrue(art.series.isNotEmpty())
        assertTrue(art.series.first().name!!.startsWith("Звездная Кровь"))
    }

    @Test
    fun multiAuthorBookDecodesBothPersons() {
        val art = artOf("meta_multi_author.json")
        assertTrue(art.persons.filter { it.role == "author" }.size >= 2)
    }

    @Test
    fun filesGroupedDecodesTheChapterModel() {
        val groups = groupsOf("files_grouped_multi.json")
        val chapters = groups.first { it.fileType == "standard_quality_mp3" }
        assertEquals(60, chapters.files.size)
        assertEquals("01.mp3", chapters.files.first().filename)
        assertTrue(chapters.files.first().seconds!! > 0)
        // The trial trap (LI0): the fragment's seconds = the FULL book duration.
        val trial = groups.first { it.fileType == "introductory_fragment_mp3" }
        assertEquals("Sample.mp3", trial.files.single().filename)
        assertEquals(47866L, trial.files.single().seconds)
    }

    @Test
    fun reviewPagesDecodeWithTheCursorChain() {
        val firstEnv = envelope("reviews_first.json")
        val nextPage = firstEnv.payload!!.pagination?.nextPage
        assertTrue(nextPage!!.startsWith("/api/arts/54990486/reviews?after="))
        assertEquals(10, reviewsOf("reviews_first.json").size)
        assertTrue(reviewsOf("reviews_first.json").all { it.isRemovedByModerator != true })
        assertTrue(reviewsOf("reviews_first.json").any { (it.likesCount ?: 0) > 0 })

        val secondEnv = envelope("reviews_next.json")
        val secondPage = reviewsOf("reviews_next.json")
        assertEquals(10, secondPage.size)
        // The chain advances (a different cursor for the next page).
        assertTrue(secondEnv.payload?.pagination?.nextPage != nextPage)
    }

    @Test
    fun farOffsetPageStillReturnsFullResultsAndANextCursor() {
        // LI0: search NEVER signals exhaustion (offset 1000 = full page 1010
        // follows) - the repository bounds the depth itself.
        val (pageData, next) = artsOf("search_offset_1000.json")
        assertEquals(10, pageData.size)
        assertTrue(next!!.contains("offset=1010"))
    }

    @Test
    fun whitespaceQueryStillReturnsFullPages() {
        // LI0: search never returns empty for any query - the honest empty
        // page comes from the repository's own bounds, never from the API.
        val (pageData, _) = artsOf("search_whitespace_query.json")
        assertEquals(10, pageData.size)
    }
}
