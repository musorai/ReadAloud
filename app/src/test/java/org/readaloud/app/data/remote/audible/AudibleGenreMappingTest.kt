// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.audible

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.domain.model.ExternalProviderId

class AudibleGenreMappingTest {

    @Test
    fun categoryLaddersAreDecodedIntoListingGenresAndRequestedInResponseGroups() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse().setBody(
                    """{"products":[{
                        "asin":"B0GENRE0001",
                        "title":"Genre Book",
                        "authors":[{"name":"Jane Writer"}],
                        "category_ladders":[
                            {"root":"Genres","ladder":[{"id":"1","name":"Fantasy"},{"id":"2","name":"Science Fiction & Fantasy"}]},
                            {"root":"Other","ladder":[{"id":"3","name":"Science Fiction & Fantasy"}]}
                        ],
                        "rating":{"overall_distribution":{"average_rating":4.8,"num_ratings":120}}
                    }]}"""
                )
            )
            val api = AudibleApi(Json { ignoreUnknownKeys = true })
            api.useTestBaseUrl(server.url("/").toString())
            val response = api.chart("US", "AvgRating", 10, categoryId = "18580606011")
            val dto = response.products.single()
            assertEquals(2, dto.categoryLadders?.size)
            val listing = AudibleListingMapper.toListing(dto, ExternalProviderId.AUDIBLE, "US")!!
            assertEquals(listOf("Fantasy", "Science Fiction & Fantasy"), listing.genres)

            val request = server.takeRequest()
            assertEquals("18580606011", request.requestUrl?.queryParameter("category_id"))
            assertTrue(request.requestUrl?.queryParameter("response_groups")!!.contains("category_ladders"))
            assertTrue(request.requestUrl?.queryParameter("response_groups")!!.contains("media"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun chartWithoutCategoryIdOmitsParam() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setBody("""{"products":[]}"""))
            val api = AudibleApi(Json { ignoreUnknownKeys = true })
            api.useTestBaseUrl(server.url("/").toString())
            api.chart("US", "BestSellers", 25)
            assertEquals(null, server.takeRequest().requestUrl?.queryParameter("category_id"))
        } finally {
            server.shutdown()
        }
    }
}
