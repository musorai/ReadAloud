// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.youtube

import java.io.IOException
import java.util.TreeMap
import java.util.concurrent.TimeUnit
import javax.inject.Singleton
import okhttp3.CookieJar
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.readaloud.app.data.remote.RateLimitException
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response

/**
 * YouTube HTTP topology (mirrors Litres `LitresHttpClient` client boundaries):
 *
 * - [apiClient]: cookie-free, redirects ON, per-call bound (`callTimeout` 25s).
 *   Used ONLY by NewPipeExtractor's `Downloader` for small metadata/player
 *   JSON/HTML payloads — NEVER for media downloads.
 * - [mediaClient]: cookie-free, redirects ON (googlevideo redirects between CDN
 *   hosts and Range must survive redirects), NO `callTimeout` (multi-hour
 *   downloads) and NO generic retry interceptor (never resend a partial Range
 *   request from byte 0). Resolves `/readaloud-link/` URLs to fresh
 *   `googlevideo.com` progressive M4A URLs transparently and strips credentials
 *   from the rewritten media request.
 */
@Singleton
class YouTubeHttpClient constructor(
    val resolver: YouTubeStreamResolver = defaultResolver(),
    private val customBase: OkHttpClient? = null,
) {

    private val base: OkHttpClient = customBase ?: OkHttpClient.Builder()
        .cookieJar(CookieJar.NO_COOKIES)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    val apiClient: OkHttpClient = base.newBuilder()
        .callTimeout(25, TimeUnit.SECONDS)
        .build()

    val gateway: YouTubeExtractorGateway get() = resolver.gateway

    val mediaClient: OkHttpClient by lazy {
        mediaClientFor(base, resolver)
    }

    /** Bounded-Range downloader for worker downloads and copy staging (open-ended GETs are throttled by googlevideo). */
    val chunkDownloader: YouTubeChunkedDownloader by lazy {
        YouTubeChunkedDownloader(resolver, base)
    }

    class OkHttpNpeDownloader(private val client: OkHttpClient) : Downloader() {
        @Throws(IOException::class)
        override fun execute(request: Request): Response {
            val okBuilder = okhttp3.Request.Builder().url(request.url())
            val reqHeaders = request.headers()
            for ((key, values) in reqHeaders) {
                if (key.equals("Accept-Encoding", true) ||
                    key.equals("Content-Length", true) ||
                    key.equals("Host", true)
                ) {
                    // Let OkHttp manage transparent gzip decompression and Host.
                    continue
                }
                for (v in values) okBuilder.addHeader(key, v)
            }
            val method = request.httpMethod().uppercase()
            val body = if (method == "POST" || method == "PUT") {
                val contentType = reqHeaders.entries.firstOrNull { it.key.equals("Content-Type", true) }
                    ?.value?.firstOrNull() ?: "application/json; charset=utf-8"
                (request.dataToSend() ?: ByteArray(0)).toRequestBody(contentType.toMediaType())
            } else {
                null
            }
            okBuilder.method(method, body)
            client.newCall(okBuilder.build()).execute().use { resp ->
                if (resp.code == 429) {
                    val retryAfter = resp.header("Retry-After")?.toLongOrNull()
                    throw RateLimitException(retryAfter)
                }
                val bodyString = resp.body?.string().orEmpty()
                val headers = TreeMap<String, List<String>>(String.CASE_INSENSITIVE_ORDER)
                headers.putAll(resp.headers.toMultimap())
                return Response(resp.code, resp.message, headers, bodyString, resp.request.url.toString())
            }
        }
    }

    companion object {
        internal fun defaultResolver(): YouTubeStreamResolver {
            val client = OkHttpClient.Builder()
                .cookieJar(CookieJar.NO_COOKIES)
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .callTimeout(25, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .build()
            return YouTubeStreamResolver(NewPipeYouTubeGateway(OkHttpNpeDownloader(client)))
        }

        /**
         * Builds a media client whose link interceptor resolves `/readaloud-link/`
         * URLs on open. Pure factory so JVM tests pass MockWebServer URLs and fake
         * resolvers without Hilt or NPE statics.
         */
        fun mediaClientFor(baseClient: OkHttpClient, resolver: YouTubeStreamResolver): OkHttpClient =
            baseClient.newBuilder()
                .cookieJar(CookieJar.NO_COOKIES)
                .followRedirects(true)
                .followSslRedirects(true)
                .callTimeout(0, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .addInterceptor(linkResolvingInterceptor(resolver))
                .build()

        fun linkResolvingInterceptor(resolver: YouTubeStreamResolver): Interceptor = Interceptor { chain ->
            val request = chain.request()
            val link = YouTubeLinks.parseLinkUrl(request.url)
                ?: return@Interceptor chain.proceed(request)

            val resumeRange = isResumeRange(request.header("Range"))
            val resolved = resolver.resolve(
                link.videoId,
                link.itag,
                requireSameStickyItag = resumeRange,
            )
            checkExpectedSize(link, resolved)
            val firstResponse = chain.proceed(rewrittenMediaRequest(request, resolved))
            if (firstResponse.code == 401 || firstResponse.code == 403) {
                firstResponse.close()
                resolver.invalidate(link.videoId, resolved.url)
                val refreshed = resolver.resolve(
                    link.videoId,
                    link.itag,
                    forceRefresh = true,
                    requireSameStickyItag = resumeRange,
                )
                checkExpectedSize(link, refreshed)
                // At most ONE transparent retry per open; the second response is returned verbatim.
                val second = chain.proceed(rewrittenMediaRequest(request, refreshed))
                // If the fresh URL ALSO failed, invalidate it so the player's queue rebuild
                // (which re-opens the same link URL) doesn't reuse the failing cached URL.
                if (second.code == 401 || second.code == 403) {
                    resolver.invalidate(link.videoId, refreshed.url)
                }
                return@Interceptor second
            }
            firstResponse
        }

        private fun checkExpectedSize(link: YouTubeLinkRef, audio: ResolvedAudio) {
            if (link.expectedSizeBytes != null && audio.contentLength > 0 &&
                link.expectedSizeBytes != audio.contentLength
            ) {
                throw YouTubeStreamUnavailableException(
                    "Resolved audio size ${audio.contentLength} differs from expected ${link.expectedSizeBytes} " +
                        "for ${link.videoId} (itag ${audio.itag})",
                )
            }
        }

        private fun isResumeRange(rangeHeader: String?): Boolean {
            if (rangeHeader == null || !rangeHeader.startsWith("bytes=")) return false
            val start = rangeHeader.removePrefix("bytes=").substringBefore('-').trim().toLongOrNull()
            return start != null && start > 0L
        }

        private fun rewrittenMediaRequest(original: okhttp3.Request, audio: ResolvedAudio): okhttp3.Request =
            original.newBuilder()
                .url(audio.url)
                .removeHeader("Authorization")
                .removeHeader("Cookie")
                .removeHeader("Proxy-Authorization")
                .header("Accept", "*/*")
                // `newBuilder()` keeps the caller's exact `Range` header — critical for resume/seek.
                .build()
    }
}
