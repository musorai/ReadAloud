// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.testing

import dagger.Module
import dagger.Provides
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import javax.inject.Singleton
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import org.readaloud.app.data.remote.librofm.LibroFmApi
import org.readaloud.app.data.remote.librofm.LibroFmHttpClient
import org.readaloud.app.di.LibroFmNetworkModule

/**
 * Replaces [LibroFmNetworkModule] in the instrumented-test graph: the API
 * points at the [LibroFmRewriteTarget] MockWebServer (the bearer-attachment
 * authority follows the target host - the scoping contract, design 7), so
 * the librofm E2E serves every fixture from the local server. Null target =
 * the production instance (libro.fm).
 */
@TestInstallIn(
    components = [SingletonComponent::class],
    replaces = [LibroFmNetworkModule::class],
)
@Module
object FakeLibroFmNetworkModule {

    @Provides
    @Singleton
    fun provideLibroFmApi(json: Json): LibroFmApi {
        val target = LibroFmRewriteTarget.baseUrl
        val authority = target?.let { t ->
            val url = t.toHttpUrlOrNull() ?: error("bad librofm rewrite target $t")
            "${url.host}:${url.port}"
        } ?: "libro.fm:443"
        return LibroFmApi(
            httpClient = LibroFmHttpClient(OkHttpClient(), setOf(authority)),
            json = json,
        ).apply { target?.let { useTestBaseUrl(it) } }
    }
}
