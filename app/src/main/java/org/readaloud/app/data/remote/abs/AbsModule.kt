// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.abs

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit
import javax.inject.Singleton
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.readaloud.app.data.remote.abs.AbsAuthInterceptor
import retrofit2.Retrofit
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import okhttp3.MediaType.Companion.toMediaType

@Module
@InstallIn(SingletonComponent::class)
object AbsModule {

    @Provides
    @Singleton
    @AbsQualified
    fun provideAbsOkHttp(
        base: OkHttpClient,
        tokenHolder: AbsTokenHolder,
        hostHolder: AbsHostHolder,
    ): OkHttpClient = base.newBuilder()
        // No RetryInterceptor here: retries would re-send whole uploads and
        // pointlessly retry 403/500-already-exists responses. Auth only -
        // the explicit interceptor set of the ABS client (F6.6). Derived from
        // the bare base client, so pool and dispatcher are shared without
        // inheriting any other client's interceptors.
        .addInterceptor(AbsAuthInterceptor(tokenHolder, hostHolder))
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.MINUTES)
        .build()

    @Provides
    @Singleton
    fun provideAbsRetrofit(@AbsQualified client: OkHttpClient, json: Json): AbsApi {
        // baseUrl is a placeholder; every call passes an absolute @Url because the
        // real base URL is user-entered at runtime.
        return Retrofit.Builder()
            .baseUrl("http://placeholder.invalid/")
            .client(client)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(AbsApi::class.java)
    }
}