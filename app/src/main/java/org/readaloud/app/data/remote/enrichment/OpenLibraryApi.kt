// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.enrichment

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import retrofit2.http.GET
import retrofit2.http.Url

/**
 * Open Library search (plan Task 16.1). Response shape recorded live on
 * 2026-12-06: `{numFound, docs:[{key, title, first_publish_year,
 * author_name[]}]}`; `key` is "/works/OLxxxW". Polite requests are carried by
 * the shared OkHttpClient (descriptive User-Agent + 429/5xx retry).
 */
interface OpenLibraryApi {

    @GET
    suspend fun searchWorks(@Url url: String): OlSearchResponse
}

@Serializable
data class OlSearchResponse(
    val numFound: Int = 0,
    val docs: List<OlDoc> = emptyList(),
)

@Serializable
data class OlDoc(
    val key: String = "",
    val title: String? = null,
    @SerialName("first_publish_year") val firstPublishYear: Int? = null,
    @SerialName("author_name") val authorName: List<String>? = null,
)