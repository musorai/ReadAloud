package org.readaloud.app.testing

import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import dagger.Module
import dagger.Provides
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.logging.HttpLoggingInterceptor
import org.readaloud.app.data.remote.RetryInterceptor
import org.readaloud.app.data.remote.internetarchive.InternetArchiveApi
import org.readaloud.app.data.remote.librivox.LibriVoxApi
import org.readaloud.app.di.ApiQualified
import org.readaloud.app.di.DownloadQualified
import retrofit2.Retrofit
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

/**
 * The CURRENT test's CDN rewrite target: the base URL of the MockWebServer the
 * running test controls. [org.readaloud.app.di.NetworkModule] is replaced by
 * [FakeNetworkModule] in the test graph, whose `@DownloadQualified` client
 * rewrites knigavuhe.org requests to this target - so a download worker's
 * Knigavuhe rotation test can serve the M9-matching CDN URL from MockWebServer
 * instead of the real CDN. Null when the test needs no rewrite: the interceptor
 * passes everything through.
 */
object CdnRewriteTarget {
    @Volatile
    var baseUrl: String? = null
}

/**
 * Replaces [org.readaloud.app.di.NetworkModule] in the test graph with the
 * SAME F6.6 topology (rule 0.2: one bare base client; purpose-built clients
 * derive from it with explicit interceptor sets), plus ONE test-only
 * interceptor on the download client: the knigavuhe.org CDN rewrite above.
 * The M9 gate (refreshChapterUrls applies only CDN-pattern track URLs) makes
 * a rotation test's fresh URL carry the real CDN shape; this rewrite routes
 * its bytes to the test's MockWebServer.
 */
@TestInstallIn(
    components = [SingletonComponent::class],
    replaces = [org.readaloud.app.di.NetworkModule::class],
)
@Module
object FakeNetworkModule {

    private const val LIBRIVOX_BASE_URL = "https://librivox.org/api/feed/"
    private const val INTERNET_ARCHIVE_BASE_URL = "https://archive.org/"
    private const val OPEN_LIBRARY_BASE_URL = "https://openlibrary.org/"
    private const val USER_AGENT = "ReadAloud/0.1 (personal audiobook app)"

    /** Wall bound for one API request, applied per call by an interceptor. */
    private const val API_CALL_TIMEOUT_MS = 30_000L

    private class UserAgentInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request().newBuilder()
                .header("User-Agent", USER_AGENT)
                .build()
            return chain.proceed(request)
        }
    }

    /** Rewrites knigavuhe.org requests to [CdnRewriteTarget.baseUrl] (same path). */
    private class CdnRewriteInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            val target = CdnRewriteTarget.baseUrl
            if (target != null && request.url.host.endsWith("knigavuhe.org")) {
                val rewritten = request.newBuilder()
                    .url(
                        target.toHttpUrl()
                            .newBuilder()
                            .encodedPath(request.url.encodedPath)
                            .query(request.url.query)
                            .build(),
                    )
                    .build()
                return chain.proceed(rewritten)
            }
            return chain.proceed(request)
        }
    }

    private fun String.toHttpUrl(): okhttp3.HttpUrl =
        toHttpUrlOrNull() ?: error("bad rewrite target $this")

    @Provides
    @Singleton
    fun provideJson(): Json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
    }

    @Provides
    @Singleton
    fun provideBaseOkHttp(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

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
        if (org.readaloud.app.BuildConfig.DEBUG) {
            builder.addInterceptor(
                HttpLoggingInterceptor().apply { level = HttpLoggingInterceptor.Level.BASIC },
            )
        }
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
        .addInterceptor(UserAgentInterceptor())
        .addInterceptor(CdnRewriteInterceptor())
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
            .callFactory(callFactory)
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
            .callFactory(callFactory)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(InternetArchiveApi::class.java)
}
