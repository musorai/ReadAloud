// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.yandex

import kotlinx.serialization.json.Json
import org.readaloud.app.data.remote.yandex.dto.YandexGraphQlRequest
import org.readaloud.app.data.remote.yandex.dto.YandexGraphQlResponse
import org.readaloud.app.data.remote.yandex.dto.YandexSearchInput
import org.readaloud.app.data.remote.yandex.dto.YandexSearchResult
import org.readaloud.app.data.remote.yandex.dto.YandexSearchVariables
import javax.inject.Inject
import javax.inject.Singleton

/**
 * GraphQL access to the Yandex Books persisted-query gateway - Yandex
 * provider design 5.
 *
 * **The gateway enforces a persisted-query allow-list** (Y0-verified: any
 * query text outside it answers `{"errors":[{"message":"Whitelist: query not
 * found"}]}`). The query constants below are stored BYTE-IDENTICALLY to the
 * whitelisted texts captured in Y0; [SEARCH_QUERY] is asserted equal to
 * `app/src/test/fixtures/yandex/query_search.graphql` by the unit test
 * (YandexGraphQlClientTest). Framing (plan R17): the test is a LOCAL-drift
 * guard - it detects accidental reformatting of the constant, not remote
 * whitelist changes. Remote re-pinning surfaces at runtime as a GraphQL
 * `errors` response, which [search] converts into
 * [YandexHttpClient.YandexUnavailableException] so the
 * federation reports the source FAILED - never a crash (design 13).
 *
 * When Yandex re-pins a query, the recovery source is the SSR page HTML /
 * the Apollo AST in the JS chunks (see fixtures README); re-pin the constant
 * AND the fixture together, keeping them byte-identical.
 */
@Singleton
class YandexGraphQlClient @Inject constructor(
    private val httpClient: YandexHttpClient,
    private val json: Json,
) {

    internal constructor(
        graphQlUrl: String,
        httpClient: YandexHttpClient,
        json: Json,
    ) : this(httpClient, json) {
        this.graphQlUrl = graphQlUrl
    }

    private var graphQlUrl: String = GRAPHQL_URL

    /**
     * Byte-identical to the whitelisted `Search` operation (Y0 capture;
     * asserted against the fixture by the unit test). Never reformat -
     * a single changed space breaks the whitelist match.
     */
    val searchQuery: String = SEARCH_QUERY

    /** Search audiobooks. Returns the parsed result or raises on failure. */
    suspend fun search(text: String, cursor: String = ""): YandexSearchResult {
        val body = json.encodeToString(
            YandexGraphQlRequest.serializer(),
            YandexGraphQlRequest(
                operationName = "Search",
                variables = YandexSearchVariables(
                    query = YandexSearchInput(cursor = cursor, query = text),
                ),
                query = SEARCH_QUERY,
            ),
        )
        val raw = httpClient.postJson(graphQlUrl, body)
        val response = runCatching { json.decodeFromString(YandexGraphQlResponse.serializer(), raw) }
            .getOrElse { throw YandexHttpClient.YandexUnavailableException("Malformed GraphQL response: ${it.message}") }
        // GraphQL errors can arrive at HTTP 200 (design 13): report FAILED.
        if (response.errors.isNotEmpty()) {
            throw YandexHttpClient.YandexUnavailableException(
                "GraphQL errors: ${response.errors.joinToString("; ") { it.message.orEmpty() }}",
            )
        }
        return response.data?.search
            ?: throw YandexHttpClient.YandexUnavailableException("GraphQL response missing search data")
    }

    companion object {
        const val GRAPHQL_URL = "https://api-gateway.bookmate.yandex.net/graphql"

        private val SEARCH_QUERY = """
            query Search(${'$'}query: SearchParamsInput!) {
                search(query: ${'$'}query) {
                    page {
                        __typename
                        ...searchSnippetAudioBookFragment
                        ...searchSnippetTextBookFragment
                        ...searchSnippetComicBookFragment
                        ...searchSnippetTextSerialFragment
                        ...bookshelfFragment
                        ...personFragment
                        ...publisherFragment
                        ...seriesFragment
                        ...topicFragment
                        ...userFragment
                    }
                    cursor
                    rankedFilter { filterType }
                    misspell { correctedText correctionType }
                }
            }
            fragment coverFragment on Cover { url ratio backgroundColorHex }
            fragment personFragment on Person { avatar { __typename ...coverFragment } name uuid worksCount roles }
            fragment bookFragment on Book { annotation name cover { __typename ...coverFragment } uuid authors { __typename ...personFragment } ageRestriction editorAnnotation }
            fragment publisherFragment on Publisher { avatar { __typename ...coverFragment } name uuid worksCount }
            fragment publisherBookFragment on Book { publisher { __typename ...publisherFragment } }
            fragment translatorsBookFragment on Book { translators { __typename ...personFragment } }
            fragment topicsBookFragment on Book { topics { name totalBook uuid } }
            fragment subscriptionLevelsFragment on Book { subscriptionLevels }
            fragment snippetBookFragment on Book { __typename ...bookFragment ...publisherBookFragment ...translatorsBookFragment ...topicsBookFragment ...subscriptionLevelsFragment }
            fragment bookTagFragment on Tag { name value }
            fragment narratorsAudioBookFragment on AudioBook { narrators { __typename ...personFragment } }
            fragment progressFragment on Progress { finished inLibrary progress isPublic }
            fragment progressAudioBookFragment on AudioBook { progress { __typename ...progressFragment } }
            fragment listenersCountAudioBookFragment on AudioBook { listenersCount }
            fragment searchSnippetAudioBookFragment on AudioBook { __typename book { __typename ...snippetBookFragment tags { __typename ...bookTagFragment } } ...narratorsAudioBookFragment ...progressAudioBookFragment ...listenersCountAudioBookFragment }
            fragment progressTextBookFragment on TextBook { progress { __typename ...progressFragment } }
            fragment readersCountTextBookFragment on TextBook { readersCount }
            fragment searchSnippetTextBookFragment on TextBook { __typename book { __typename ...snippetBookFragment tags { __typename ...bookTagFragment } } ...progressTextBookFragment ...readersCountTextBookFragment }
            fragment progressComicBookFragment on ComicBook { progress { __typename ...progressFragment } }
            fragment readersCountComicBookFragment on ComicBook { readersCount }
            fragment searchSnippetComicBookFragment on ComicBook { __typename book { __typename ...snippetBookFragment tags { __typename ...bookTagFragment } } ...progressComicBookFragment ...readersCountComicBookFragment }
            fragment textSerialFragment on TextSerial { book { __typename ...bookFragment } }
            fragment episodesTextSerialFragment on TextSerial { episodes { total } }
            fragment readersCountTextSerialFragment on TextSerial { readersCount }
            fragment searchSnippetTextSerialFragment on TextSerial { __typename book { __typename ...snippetBookFragment tags { __typename ...bookTagFragment } } ...textSerialFragment ...episodesTextSerialFragment ...readersCountTextSerialFragment }
            fragment userFragment on User { avatar { __typename ...coverFragment } name uuid followersCount login }
            fragment bookshelfFragment on Bookshelf { cover { __typename ...coverFragment } name uuid user { __typename ...userFragment } posts { total } followersCount description }
            fragment seriesFragment on Series { authors { __typename ...personFragment } cover { __typename ...coverFragment } name uuid items { followersCount total } }
            fragment topicFragment on Topic { name slug totalBook uuid parent { name slug totalBook uuid } }
        """.trimIndent() + "\n"
    }
}
