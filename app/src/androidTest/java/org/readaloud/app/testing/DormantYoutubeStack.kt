// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.testing

import org.readaloud.app.data.local.RoomBookCache
import org.readaloud.app.data.local.db.ReadAloudDatabase
import org.readaloud.app.data.remote.youtube.YouTubeExtractorGateway
import org.readaloud.app.data.remote.youtube.YouTubeHttpClient
import org.readaloud.app.data.remote.youtube.YouTubeStreamResolver
import org.readaloud.app.data.repository.YouTubeBookRepository

/** Constructor-only YouTube collaborator for tests that never exercise YOUTUBE (mirrors DormantLitresStack). */
object DormantYoutubeStack {
    private val gateway = object : YouTubeExtractorGateway {
        override fun search(query: String) = error("dormant youtube")
        override fun searchNext(query: String, continuationHandle: Any) = error("dormant youtube")
        override fun videoInfo(videoId: String) = error("dormant youtube")
        override fun playlistPage(playlistUrl: String) = error("dormant youtube")
        override fun playlistNextPage(playlistUrl: String, continuationHandle: Any) = error("dormant youtube")
    }

    fun over(database: ReadAloudDatabase): YouTubeBookRepository = YouTubeBookRepository(
        httpClient = YouTubeHttpClient(YouTubeStreamResolver(gateway)),
        bookDao = database.bookDao(),
        chapterDao = database.chapterDao(),
        searchCacheDao = database.searchCacheDao(),
        bookCache = RoomBookCache(database, database.bookDao(), database.chapterDao()),
        json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true },
    )
}
