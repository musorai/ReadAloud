package org.readaloud.app.di

import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.json.Json
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.logging.HttpLoggingInterceptor
import org.readaloud.app.data.remote.RetryInterceptor
import org.readaloud.app.data.remote.internetarchive.InternetArchiveApi
import org.readaloud.app.data.remote.librivox.LibriVoxApi
import retrofit2.Retrofit
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

/**
 * HTTP client topology (review remediation F6.6, rule 0.2):
 *
 * - ONE BARE BASE client (unqualified) owns the connection pool and
 *   dispatcher. It has NO interceptors and NO call timeout - OkHttp's call
 *   timeout covers reading the whole body, so a client-wide one would cut off
 *   audio downloads and streams.
 * - Every purpose-built client derives from that base with `newBuilder()`,
 *   never from another derived client, so interceptor sets never stack:
 *   - [ApiQualified]: RetryInterceptor, ReadAloud User-Agent, BASIC logging
 *     in debug builds only (F6.5/S1), and a PER-CALL timeout set by an
 *     interceptor on every request (API answers are small; the timeout must
 *     not live on the client, where it would also bound a leaked body read).
 *   - [DownloadQualified]: ReadAloud User-Agent only - no retry (never resend
 *     a resumed Range download from byte 0) and no call timeout.
 *   - `@AbsQualified` (AbsModule): the auth interceptor only, NO retry (it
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

    /** The bare base client: pool, dispatcher, plain timeouts, nothing else. */
    @Provides
    @Singleton
    fun provideBaseOkHttp(): OkHttpClient = OkHttpClient.Builder()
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

    /** Sets the call timeout on EVERY request that passes through, per call. */
    internal class ApiCallTimeout : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            chain.call().timeout().timeout(API_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            return chain.proceed(chain.request())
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
        return builder
            .addInterceptor(ApiCallTimeout())
            .build()
    }

    @Provides
    @Singleton
    @DownloadQualified
    fun provideDownloadOkHttp(base: OkHttpClient): OkHttpClient = base.newBuilder()
        // UA only: no retry interceptor, no call timeout, no logging.
        .addInterceptor(UserAgentInterceptor())
        .build()

    @Provides
    @Singleton
    fun provideLibriVoxApi(@ApiQualified client: OkHttpClient, json: Json): LibriVoxApi =
        Retrofit.Builder()
            .baseUrl(LIBRIVOX_BASE_URL)
            .client(client)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(LibriVoxApi::class.java)

    @Provides
    @Singleton
    fun provideOpenLibraryApi(@ApiQualified client: OkHttpClient, json: Json):
        org.readaloud.app.data.remote.enrichment.OpenLibraryApi =
        Retrofit.Builder()
            .baseUrl(OPEN_LIBRARY_BASE_URL)
            .client(client) // retry + User-Agent + per-call timeout + debug-only logging
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(org.readaloud.app.data.remote.enrichment.OpenLibraryApi::class.java)

    @Provides
    @Singleton
    fun provideInternetArchiveApi(@ApiQualified client: OkHttpClient, json: Json): InternetArchiveApi =
        Retrofit.Builder()
            .baseUrl(INTERNET_ARCHIVE_BASE_URL)
            .client(client) // retry + User-Agent + per-call timeout + debug-only logging
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(InternetArchiveApi::class.java)
}
