// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.di

import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.logging.HttpLoggingInterceptor
import org.readaloud.app.data.remote.RetryInterceptor
import org.readaloud.app.data.remote.abs.AbsHostHolder
import org.readaloud.app.data.remote.server.CleartextPolicyInterceptor
import org.readaloud.app.data.remote.server.ServerAuthRegistry
import org.readaloud.app.data.remote.internetarchive.InternetArchiveApi
import org.readaloud.app.data.remote.librivox.LibriVoxApi
import retrofit2.Retrofit
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

/**
 * HTTP client topology (review remediation F6.6, rule 0.2):
 *
 * - ONE BARE BASE client (unqualified) owns the connection pool and
 *   dispatcher. It has only the cookie-free cleartext policy and NO call
 *   timeout - OkHttp's call timeout covers reading the whole body, so a
 *   client-wide one would cut off
 *   audio downloads and streams.
 * - Every purpose-built client derives from that base with `newBuilder()`,
 *   never from another derived client, so interceptor sets never stack:
 *   - [ApiQualified]: RetryInterceptor, ReadAloud User-Agent, BASIC logging
 *     in debug builds only (F6.5/S1), and a PER-CALL timeout set by an
 *     interceptor on every request (API answers are small; the timeout must
 *     not live on the client, where it would also bound a leaked body read).
 *   - [DownloadQualified]: ReadAloud User-Agent only - no retry (never resend
 *     a resumed Range download from byte 0) and no call timeout.
 *   - `@AbsQualified` (AbsModule): adds the auth interceptor, NO retry (it
 *     would resend uploads and pointlessly retry 403/already-exists).
 *   - The scrapers (AknigaHttpClient, KnigavuheHttpClient): their OWN cookie
 *     jar and a browser User-Agent per request - NOT the shared
 *     RetryInterceptor and NOT the ReadAloud UA (akniga answers a
 *     non-browser UA with 403/"Hacking attemp!").
 */
@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {

    private const val LIBRIVOX_BASE_URL = "https://librivox.org/api/feed/"
    private const val INTERNET_ARCHIVE_BASE_URL = "https://archive.org/"
    private const val OPEN_LIBRARY_BASE_URL = "https://openlibrary.org/"
    private const val USER_AGENT = "ReadAloud/0.1 (personal audiobook app)"

    /** Wall bound for one API request, applied per call by an interceptor. */
    private const val API_CALL_TIMEOUT_MS = 30_000L

    @Provides
    @Singleton
    fun provideJson(): Json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
    }

    /** The bare base client: shared pool/dispatcher, cookie-free, LAN policy. */
    @Provides
    @Singleton
    fun provideBaseOkHttp(hostHolder: AbsHostHolder): OkHttpClient {
        val registry = ServerAuthRegistry()
        return buildBaseOkHttp(
            CleartextPolicyInterceptor { url -> registry.matches(hostHolder.host.value, url) },
        )
    }

    /** Test-module entry point: loopback fixtures remain available without ABS config. */
    internal fun provideBaseOkHttp(): OkHttpClient = buildBaseOkHttp(CleartextPolicyInterceptor())

    private fun buildBaseOkHttp(cleartextPolicy: CleartextPolicyInterceptor): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor(cleartextPolicy)
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()

    /** The ReadAloud User-Agent, applied per derived client where allowed. */
    internal class UserAgentInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request().newBuilder()
            .header("User-Agent", USER_AGENT)
                .build()
            return chain.proceed(request)
        }
    }

    /**
     * The API call factory (review fix, F6.6/M2): sets the call timeout on
     * every NEW call BEFORE it executes. An interceptor cannot do this -
     * OkHttp schedules the call timeout in execute()/AsyncCall.run() before
     * the interceptor chain runs, so a timeout set inside the chain never
     * fires (verified against OkHttp 4.12: only the read timeout fired).
     * Retrofit routes every API call through this factory.
     */
    internal class ApiCallFactory(
        private val client: OkHttpClient,
        val timeoutMillis: Long,
    ) : okhttp3.Call.Factory {
        override fun newCall(request: Request): Call =
            client.newCall(request).apply {
                timeout().timeout(timeoutMillis, TimeUnit.MILLISECONDS)
            }
    }

    @Provides
    @Singleton
    @ApiQualified
    fun provideApiOkHttp(base: OkHttpClient): OkHttpClient {
        val builder = base.newBuilder()
            .addInterceptor(RetryInterceptor())
            .addInterceptor(UserAgentInterceptor())
        // F6.5 (S1): release builds never log request lines (URLs carry the
        // user's search terms); debug builds keep BASIC logging.
        if (org.readaloud.app.BuildConfig.DEBUG) {
            builder.addInterceptor(
                HttpLoggingInterceptor().apply { level = HttpLoggingInterceptor.Level.BASIC },
            )
        }
        // NO client-wide callTimeout and NO timeout interceptor: the call
        // timeout is per call, set by [ApiCallFactory] before execution.
        return builder.build()
    }

    @Provides
    @Singleton
    @ApiQualified
    fun provideApiCallFactory(@ApiQualified client: OkHttpClient): okhttp3.Call.Factory =
        ApiCallFactory(client, API_CALL_TIMEOUT_MS)

    @Provides
    @Singleton
    @DownloadQualified
    fun provideDownloadOkHttp(base: OkHttpClient): OkHttpClient = base.newBuilder()
        // UA only: no retry interceptor, no call timeout, no logging.
        .addInterceptor(UserAgentInterceptor())
        .build()

    @Provides
    @Singleton
    fun provideLibriVoxApi(
        @ApiQualified callFactory: okhttp3.Call.Factory,
        json: Json,
    ): LibriVoxApi =
        Retrofit.Builder()
            .baseUrl(LIBRIVOX_BASE_URL)
            .callFactory(callFactory)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(LibriVoxApi::class.java)

    @Provides
    @Singleton
    fun provideOpenLibraryApi(
        @ApiQualified callFactory: okhttp3.Call.Factory,
        json: Json,
    ): org.readaloud.app.data.remote.enrichment.OpenLibraryApi =
        Retrofit.Builder()
            .baseUrl(OPEN_LIBRARY_BASE_URL)
            .callFactory(callFactory) // retry + User-Agent client, per-call timeout factory
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(org.readaloud.app.data.remote.enrichment.OpenLibraryApi::class.java)

    @Provides
    @Singleton
    fun provideInternetArchiveApi(
        @ApiQualified callFactory: okhttp3.Call.Factory,
        json: Json,
    ): InternetArchiveApi =
        Retrofit.Builder()
            .baseUrl(INTERNET_ARCHIVE_BASE_URL)
            .callFactory(callFactory) // retry + User-Agent client, per-call timeout factory
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(InternetArchiveApi::class.java)
}
