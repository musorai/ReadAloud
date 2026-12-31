// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.di

import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.Provides
import javax.inject.Singleton
import kotlinx.serialization.json.Json
import org.readaloud.app.data.remote.librofm.LibroFmApi
import org.readaloud.app.data.remote.librofm.LibroFmHttpClient

/**
 * The libro.fm network binding (LIBROFM provider design 9, plan L1.3/L2.4):
 * module-provided so the instrumented-test graph can REPLACE it
 * (TestInstallIn) with an instance pointed at the test's MockWebServer -
 * the same topology philosophy as [NetworkModule] (nothing copied; the
 * production wiring stays the tested wiring).
 */
@Module
@InstallIn(SingletonComponent::class)
object LibroFmNetworkModule {

    @Provides
    @Singleton
    fun provideLibroFmApi(json: Json): LibroFmApi =
        LibroFmApi(httpClient = LibroFmHttpClient(), json = json)
}
