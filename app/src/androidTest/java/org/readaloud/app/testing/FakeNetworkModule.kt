package org.readaloud.app.testing

import dagger.Module
import dagger.Provides
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import org.readaloud.app.data.remote.RetryInterceptor
import org.readaloud.app.data.remote.internetarchive.InternetArchiveApi
import org.readaloud.app.data.remote.librivox.LibriVoxApi
import org.readaloud.app.di.ApiQualified
import org.readaloud.app.di.DownloadQualified
import org.readaloud.app.di.NetworkModule
import javax.inject.Singleton

/**
 * The CURRENT test's CDN rewrite target: the base URL of the MockWebServer the
 * running test controls. [FakeNetworkModule] adds an interceptor on the
 * `@DownloadQualified` client that rewrites knigavuhe.org requests to this
 * target - so a download worker's Knigavuhe rotation test can serve the M9
 * CDN-shaped fresh URL from MockWebServer instead of the real CDN. Null when
 * the test needs no rewrite: the interceptor passes everything through.
 */
object CdnRewriteTarget {
    @Volatile
    var baseUrl: String? = null
}

/**
 * The libro.fm rewrite target (LIBROFM provider plan L3, instrumented E2E):
 * the base URL of the MockWebServer serving the librofm fixtures. The
 * `@DownloadQualified` client's rewrite interceptor routes BOTH the API
 * calls and the signed CDN part downloads (hosts ending `libro.fm`) to this
 * target when set; null passes everything through.
 */
object LibroFmRewriteTarget {
    @Volatile
    var baseUrl: String? = null
}

/** The test-only interceptor behind [CdnRewriteTarget] (visible to AbsModuleTest's graph assertions). */
class CdnRewriteInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val target = CdnRewriteTarget.baseUrl
        if (target != null && request.url.host.endsWith("knigavuhe.org")) {
            val rewritten = request.newBuilder()
                .url(
                    target.toHttpUrlOrNull()
                        ?.newBuilder()
                        ?.encodedPath(request.url.encodedPath)
                        ?.query(request.url.query)
                        ?.build()
                        ?: request.url,
                )
                .build()
            return chain.proceed(rewritten)
        }
        val libroFmTarget = LibroFmRewriteTarget.baseUrl
        if (libroFmTarget != null && request.url.host.endsWith("libro.fm")) {
            val rewritten = request.newBuilder()
                .url(
                    libroFmTarget.toHttpUrlOrNull()
                        ?.newBuilder()
                        ?.encodedPath(request.url.encodedPath)
                        ?.query(request.url.query)
                        ?.build()
                        ?: request.url,
                )
                .build()
            return chain.proceed(rewritten)
        }
        return chain.proceed(request)
    }
}

private fun String.toTestHttpUrl(): okhttp3.HttpUrl =
    toHttpUrlOrNull() ?: error("bad rewrite target $this")

/**
 * Replaces [NetworkModule] in the test graph by CALLING NetworkModule's own
 * providers - nothing is copied, so the production topology stays tested
 * (AbsModuleTest asserts the real interceptor classes) - and adds exactly ONE
 * test-only interceptor to the `@DownloadQualified` client: the knigavuhe.org
 * CDN rewrite above. The M9 gate (refreshChapterUrls applies only CDN-pattern
 * track URLs) makes a rotation test's fresh URL carry the real CDN shape; the
 * rewrite routes its bytes to the test's MockWebServer.
 */
@TestInstallIn(
    components = [SingletonComponent::class],
    replaces = [NetworkModule::class],
)
@Module
object FakeNetworkModule {

    @Provides
    @Singleton
    fun provideJson(): Json = NetworkModule.provideJson()

    @Provides
    @Singleton
    fun provideBaseOkHttp(): OkHttpClient = NetworkModule.provideBaseOkHttp()

    @Provides
    @Singleton
    @ApiQualified
    fun provideApiOkHttp(base: OkHttpClient): OkHttpClient = NetworkModule.provideApiOkHttp(base)

    @Provides
    @Singleton
    @ApiQualified
    fun provideApiCallFactory(@ApiQualified client: OkHttpClient): okhttp3.Call.Factory =
        NetworkModule.provideApiCallFactory(client)

    @Provides
    @Singleton
    @DownloadQualified
    fun provideDownloadOkHttp(base: OkHttpClient): OkHttpClient =
        NetworkModule.provideDownloadOkHttp(base).newBuilder()
            .addInterceptor(CdnRewriteInterceptor())
            .build()

    @Provides
    @Singleton
    fun provideLibriVoxApi(
        @ApiQualified callFactory: okhttp3.Call.Factory,
        json: Json,
    ): LibriVoxApi = NetworkModule.provideLibriVoxApi(callFactory, json)

    @Provides
    @Singleton
    fun provideOpenLibraryApi(
        @ApiQualified callFactory: okhttp3.Call.Factory,
        json: Json,
    ): org.readaloud.app.data.remote.enrichment.OpenLibraryApi =
        NetworkModule.provideOpenLibraryApi(callFactory, json)

    @Provides
    @Singleton
    fun provideInternetArchiveApi(
        @ApiQualified callFactory: okhttp3.Call.Factory,
        json: Json,
    ): InternetArchiveApi = NetworkModule.provideInternetArchiveApi(callFactory, json)

    /**
     * The libro.fm API, pointed at the test's MockWebServer through the
     * [LibroFmRewriteTarget] knob when set (LIBROFM plan L3 instrumented
     * E2E): the repository, the auth manager and the download worker all
     * resolve their manifest/detail/token calls through this instance. The
     * bearer-attachment authority allow-list follows the target host (the
     * scoping contract, design 7) so the E2E can also assert the token
     * reaches only the rewritten API host.
     */
    @Provides
    @Singleton
    fun provideLibroFmApi(json: Json): org.readaloud.app.data.remote.librofm.LibroFmApi {
        val target = org.readaloud.app.testing.LibroFmRewriteTarget.baseUrl
        val authority = target?.let { t ->
            val url = t.toHttpUrlOrNull() ?: error("bad librofm rewrite target $t")
            "${url.host}:${url.port}"
        } ?: "libro.fm:443"
        return org.readaloud.app.data.remote.librofm.LibroFmApi(
            httpClient = org.readaloud.app.data.remote.librofm.LibroFmHttpClient(
                OkHttpClient(),
                setOf(authority),
            ),
            json = json,
        ).apply { target?.let { useTestBaseUrl(it) } }
    }
}
