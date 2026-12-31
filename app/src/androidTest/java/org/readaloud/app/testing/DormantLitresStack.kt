// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.testing

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.json.Json
import org.readaloud.app.data.local.RoomBookCache
import org.readaloud.app.data.local.db.ReadAloudDatabase
import org.readaloud.app.data.local.prefs.AndroidSecretCipher
import org.readaloud.app.data.local.prefs.SecureSecretStore
import org.readaloud.app.data.remote.litres.LitresApi
import org.readaloud.app.data.remote.litres.LitresAuthManager
import org.readaloud.app.data.remote.litres.LitresCookieStore
import org.readaloud.app.data.remote.litres.LitresHttpClient
import org.readaloud.app.data.remote.litres.LitresSessionBootstrap
import org.readaloud.app.data.repository.LitresBookRepository

/**
 * A dormant-but-real Litres stack for androidTest repositories whose
 * constructors require the Litres collaborators while the tested paths
 * (LIBRO_FM / akniga downloads) never call them. Backed by the test graph's
 * in-memory database and an in-memory secret store; no network endpoint is
 * contacted unless a test drives a Litres path itself.
 */
object DormantLitresStack {

    /** The collaborators wired into DownloadRepositoryImpl. */
    class Stack(
        val bookRepository: LitresBookRepository,
        val sessionBootstrap: LitresSessionBootstrap,
    )

    fun over(database: ReadAloudDatabase): Stack {
        val json = Json { ignoreUnknownKeys = true }
        val cookieStore = LitresCookieStore(
            SecureSecretStore(InMemoryPreferencesDataStore(), AndroidSecretCipher()),
        )
        val authManager = LitresAuthManager(
            cookieStore,
            CoroutineScope(SupervisorJob() + Dispatchers.IO),
        )
        val bootstrap = LitresSessionBootstrap(authManager)
        val repository = LitresBookRepository(
            api = LitresApi(LitresHttpClient(cookieStore), json),
            json = json,
            bookDao = database.bookDao(),
            chapterDao = database.chapterDao(),
            searchCacheDao = database.searchCacheDao(),
            bookCache = RoomBookCache(database, database.bookDao(), database.chapterDao()),
            cookieStore = cookieStore,
            authManager = authManager,
            bootstrap = bootstrap,
        )
        return Stack(repository, bootstrap)
    }
}
