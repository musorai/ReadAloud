// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.di

import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.Provides
import javax.inject.Singleton
import kotlinx.serialization.json.Json
import org.readaloud.app.data.local.prefs.SecretKey
import org.readaloud.app.data.local.prefs.SecureSecretStore
import org.readaloud.app.data.remote.litres.LitresApi
import org.readaloud.app.data.remote.litres.LitresCookieStore
import org.readaloud.app.data.remote.litres.LitresHttpClient

/**
 * The Litres network binding (LITRES_PROVIDER_DESIGN 9, plan LI1.3):
 * module-provided so the instrumented-test graph can REPLACE it
 * (TestInstallIn) with an instance pointed at the test's MockWebServer -
 * the same topology philosophy as [LibroFmNetworkModule].
 */
@Module
@InstallIn(SingletonComponent::class)
object LitresNetworkModule {

    @Provides
    @Singleton
    fun provideLitresCookieStore(secretStore: SecureSecretStore): LitresCookieStore =
        LitresCookieStore(secretStore)

    @Provides
    @Singleton
    fun provideLitresHttpClient(cookieStore: LitresCookieStore): LitresHttpClient =
        LitresHttpClient(cookieStore)

    @Provides
    @Singleton
    fun provideLitresApi(httpClient: LitresHttpClient, json: Json): LitresApi =
        LitresApi(httpClient = httpClient, json = json)
}
