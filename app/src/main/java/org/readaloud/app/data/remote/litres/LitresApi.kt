// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.litres

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.readaloud.app.data.remote.litres.dto.LitresArt
import org.readaloud.app.data.remote.litres.dto.LitresEnvelope
import org.readaloud.app.data.remote.litres.dto.LitresFileGroup
import org.readaloud.app.data.remote.litres.dto.LitresPagination
import org.readaloud.app.data.remote.litres.dto.LitresReviewsPage
import org.readaloud.app.data.remote.litres.dto.LitresSearchPage

/**
 * Typed Litres foundation-API calls (LITRES_PROVIDER_DESIGN 5, plan LI1.4).
 * Transport lives in [LitresHttpClient] (the two request policies, retries,
 * exceptions); this class pins the paths and decodes. Malformed bodies raise
 * [LitresHttpClient.LitresUnavailableException] - a parse failure is never a
 * crash and never cached as empty.
 *
 * **The cursor resolution rule (LI0, the plan's LI2 contract):** the API's
 * `pagination.next_page` paths are relative and use an `/api/...` prefix
 * that is an ALIAS for `/foundation/api/...` on the same host - the literal
 * `/api/...` path 404s. [resolveCursor] replaces the prefix; anything else
 * (absolute URL, foreign host) is refused - never fetched - and null IS the
 * pagination end the repository may act on.
 */
@Singleton
class LitresApi @Inject constructor(
    private val httpClient: LitresHttpClient,
    private val json: Json,
) {

    internal var baseUrl: String = "https://api.litres.ru"
        private set

    internal fun useTestBaseUrl(url: String) {
        baseUrl = url
    }

    /** Search one raw page (the repository owns the cursor contract). */
    suspend fun search(query: String, offset: Int): Pair<LitresSearchPage, LitresPagination?> {
        val url = "$baseUrl/foundation/api/arts" +
            "?searches=" + java.net.URLEncoder.encode(query, "UTF-8") +
            "&types=1&offset=$offset"
        val (data, pagination) = envelope(httpClient.getAnonymous(url))
        // `payload.data` is the ART ARRAY; pagination is its envelope sibling.
        val arts = json.decodeFromString(
            kotlinx.serialization.builtins.ListSerializer(LitresArt.serializer()),
            json.encodeToString(JsonElement.serializer(), data),
        )
        return LitresSearchPage(data = arts) to pagination
    }

    /** Book metadata (anonymous tier; the entitled confirmation is LI4). */
    suspend fun art(bookId: Long): LitresArt {
        val (data, _) = envelope(httpClient.getAnonymous("$baseUrl/foundation/api/arts/$bookId"))
        require(data is JsonObject) { "arts/{id} payload is not an object" }
        return json.decodeFromString(LitresArt.serializer(), data.toString())
    }

    /** The chapter/file listing (anonymous; the entitled BYTES need the session client). */
    suspend fun filesGrouped(bookId: Long): List<LitresFileGroup> {
        val (data, _) = envelope(httpClient.getAnonymous("$baseUrl/foundation/api/arts/$bookId/files/grouped"))
        // `payload.data` is the GROUP ARRAY (decoding it into the wrapper
        // object broke the release build - the LitresDtoTest decodes the
        // element lists directly, which is why the JVM suite missed it; the
        // MockWebServer regression test now covers the envelope path).
        return json.decodeFromString(
            kotlinx.serialization.builtins.ListSerializer(
                org.readaloud.app.data.remote.litres.dto.LitresFileGroup.serializer()),
            json.encodeToString(JsonElement.serializer(), data),
        )
    }

    /** One reviews page; [afterCursor] is the raw `after` value (nullable). */
    suspend fun reviews(bookId: Long, afterCursor: String? = null): Pair<LitresReviewsPage, LitresPagination?> {
        val url = "$baseUrl/foundation/api/arts/$bookId/reviews" +
            (afterCursor?.let { "?after=" + java.net.URLEncoder.encode(it, "UTF-8") } ?: "")
        val (data, pagination) = envelope(httpClient.getAnonymous(url))
        val reviews = json.decodeFromString(
            kotlinx.serialization.builtins.ListSerializer(
                org.readaloud.app.data.remote.litres.dto.LitresReview.serializer()),
            json.encodeToString(JsonElement.serializer(), data),
        )
        return LitresReviewsPage(data = reviews) to pagination
    }

    /**
     * The free-collection facets (LI0.4 addendum, the owner's free-books
     * feature): anonymous, `limit=24` items per page sorted by popularity,
     * every item `is_free: true` `art_type: 1` (LI0.4 fixture). [offset]
     * follows the same cursor rule as search.
     */
    suspend fun freeCollectionArts(offset: Int): Pair<LitresSearchPage, LitresPagination?> {
        val url = "$baseUrl/foundation/api/collections/collections/besplatnie-knigi/arts/facets" +
            "?art_types=audiobook&is_for_pda=false&limit=24&o=popular&offset=$offset"
        val (data, pagination) = envelope(httpClient.getAnonymous(url))
        // `payload.data` is the ART ARRAY (the release bug: it was decoded
        // into the wrapper OBJECT - the emulator smoke caught it live).
        val arts = json.decodeFromString(
            kotlinx.serialization.builtins.ListSerializer(LitresArt.serializer()),
            json.encodeToString(JsonElement.serializer(), data),
        )
        return LitresSearchPage(data = arts) to pagination
    }

    /**
     * The chapter-link endpoint URL (design 6 rev-2): chapter `audioUrl`
     * stores THIS stable logical URL; the player's Litres media client
     * resolves it to the signed `content.litres.ru` URL transparently
     * (LI0.4: the signed URL expires in ~19 minutes, so the stable
     * reference is the link endpoint, never a signed URL).
     */
    fun chapterLinkUrl(fileId: Long): String =
        "$baseUrl/foundation/api/arts/files/$fileId/link"

    /** The entitled chapter's signed link, fetched WITH the session (LI0.4
     *  -verified: the session-id header is the credential; free-owned books
     *  answer 200, unentitled paid chapters answer 401 with the "fragment"
     *  detail). Raw body: the caller parses `payload.data.link`. */
    suspend fun chapterLinkBody(fileId: Long): String =
        httpClient.getEntitled("$baseUrl/foundation/api/arts/files/$fileId/link")

    /**
     * Resolves the API's relative `next_page` path against this base URL by
     * replacing the `/api` alias with `/foundation/api` (LI0: the literal
     * `/api/...` path 404s). Returns null when the path is not a recognized
     * same-origin cursor (absolute URLs and foreign hosts are refused -
     * never fetched), which is the pagination END.
     */
    fun resolveCursor(nextPage: String?): String? {
        if (nextPage == null) return null
        if (!nextPage.startsWith("/api/")) return null
        return "$baseUrl/foundation/api" + nextPage.removePrefix("/api")
    }

    /** The entitled chapter audio URL (constructed, design 6 - K0 pins the
     *  purchased variant). Streamed through the SESSION client by the
     *  player/download workers; never fetched whole by the repository. */
    fun entitledChapterUrl(bookId: Long, fileId: Long, filename: String?): String =
        "$WWW/download_book_subscr/$bookId/$fileId/${filename ?: "audio.mp3"}"

    /** The store's own anonymous trial fragment (Range-verified 206). */
    fun trialUrl(bookId: Long): String = "$PARTNERS/get_mp3_trial/$bookId.mp3"

    /** Reads the envelope: (payload.data, payload.pagination). */
    private fun envelope(body: String): Pair<JsonElement, LitresPagination?> {
        val env = json.decodeFromString(LitresEnvelope.serializer(), body)
        val data = env.payload?.data
            ?: throw LitresHttpClient.LitresUnavailableException(
                "Litres payload missing (status ${env.status}, " +
                    "error ${env.error?.type})",
            )
        return data to env.payload.pagination
    }

    companion object {
        const val WWW = "https://www.litres.ru"
        const val PARTNERS = "https://partnersdnld.litres.ru"
    }
}
