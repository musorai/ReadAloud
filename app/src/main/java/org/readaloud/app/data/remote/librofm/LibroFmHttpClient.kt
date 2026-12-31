// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.librofm

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * HTTP session for the libro.fm app API - LIBROFM provider design 5.
 *
 * Host rules (design 5, plan L1.3):
 * - API calls go ONLY to `libro.fm` (no separate API host). The website HTML
 *   is bot-gated (L0: 403 to non-browser UAs) and is never requested; a
 *   bot-gate/challenge-shaped response from anywhere degrades to
 *   [LibroFmHttpClient.LibroFmForbiddenException] (never retried into).
 * - **Redirect-safe credential attachment (the ABS/Yandex scoping rule):**
 *   redirects are followed MANUALLY and the bearer token ([CREDENTIAL_PREFIX])
 *   is attached only while the request stays on an allowed host AND an API
 *   path (`/api/`). A 3xx to any other host is followed credential-free -
 *   the token can never leak through a redirect.
 * - The bearer arrives in L2; this client ships the mechanism (the Yandex
 *   R11 lesson: transport safety does not wait for the credential).
 *
 * No global serial mutex (Knigavuhe finding 2 lesson): JSON over HTTPS, no
 * anti-bot edge observed on API paths at polite rates (L0.5: 10 requests @
 * 1/s all 200). Bounded retries with backoff on 429/5xx only; any other
 * non-2xx raises. 403 raises [LibroFmForbiddenException] - the failure
 * matrix (design 5) separates the API-401 session ladder from CDN-4xx
 * signed-URL refreshes, which the download worker distinguishes BY HOST
 * (API 401 = session expired; a CDN 403/404 is a stale signed URL).
 */
@Singleton
class LibroFmHttpClient internal constructor(
    client: OkHttpClient,
    private val allowedAuthorities: Set<String>,
) {
    /** Also enforces manual redirects: OkHttp's auto-follow copies custom
     *  headers cross-host, which would leak the bearer (class KDoc). */
    private val client: OkHttpClient = client.newBuilder()
        .followRedirects(false)
        .build()

    @Inject
    constructor() : this(
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build(),
        ALLOWED_AUTHORITIES,
    )

    private fun isApiAuthority(url: okhttp3.HttpUrl): Boolean =
        "${url.host}:${url.port}" in allowedAuthorities && url.encodedPath.startsWith(API_PATH_PREFIX)

    /**
     * GET with bounded retries on 429/5xx (backoff 1.5s, 3s). Redirects are
     * followed manually with credential stripping (class KDoc). A bot-gate
     * body raises [LibroFmForbiddenException]; 401 raises
     * [LibroFmUnauthorizedException]; 403 raises
     * [LibroFmForbiddenException].
     */
    suspend fun get(url: String, bearerToken: String? = null): String =
        execute(Request.Builder().url(url).get(), url, bearerToken)

    suspend fun postJson(url: String, body: String, bearerToken: String? = null): String =
        execute(
            Request.Builder()
                .url(url)
                .post(body.toRequestBody("application/json".toMediaType())),
            url,
            bearerToken,
        )

    private suspend fun execute(
        builder: Request.Builder,
        originalUrl: String,
        bearerToken: String?,
    ): String = withContext(Dispatchers.IO) {
        var lastError: Exception? = null
        for (attempt in 0..MAX_RETRIES) {
            if (attempt > 0) delay(RETRY_BACKOFF_MS * attempt)
            try {
                var current = builder.build()
                var token = bearerToken
                var hops = 0
                while (true) {
                    val request = current.newBuilder().apply {
                        header("Accept", "application/json")
                        // The header contract (design 5; L0 pinned 7.38.2 -
                        // a new 404 shape on details is the update trigger).
                        header("X-LibroFm-AppVer", APP_VER)
                        header("X-LibroFm-Device", DEVICE)
                        header("X-LibroFm-OsVer", OS_VER)
                        // The real OkHttp User-Agent is sent automatically
                        // (the official app is an OkHttp client; the only
                        // pinned value is the AppVer header).
                        if (token != null && isApiAuthority(current.url)) {
                            header(AUTHORIZATION, CREDENTIAL_PREFIX + token)
                        }
                    }.build()
                    val response = client.newCall(request).execute()
                    // Read the body and close BEFORE handling the status: the
                    // 429/5xx branch must be able to `break` out of the hop
                    // loop (backoff + the retry budget live on the outer
                    // attempt loop) - a use{} lambda cannot `break`, and
                    // letting the loop re-issue inline would request forever
                    // without ever consulting the budget (the L1.6 hang).
                    val code = response.code
                    val location = response.header("Location")
                    val body = try {
                        response.body?.string() ?: ""
                    } finally {
                        response.close()
                    }
                    when {
                        code in 300..399 && location != null -> {
                            if (++hops > MAX_REDIRECTS) {
                                throw LibroFmUnavailableException("Redirect loop at $originalUrl")
                            }
                            val next = current.url.resolve(location)
                                ?: throw LibroFmUnavailableException("Unresolvable redirect at $originalUrl")
                            token = if (isApiAuthority(next)) token else null
                            current = Request.Builder().url(next).get().build()
                        }
                        code in 200..299 -> {
                            if (looksLikeBotGate(body)) {
                                throw BotGateException(
                                    "Bot-gate page at ${current.url} (protection is never bypassed)",
                                )
                            }
                            return@withContext body
                        }
                        code == 401 -> throw LibroFmUnauthorizedException(
                            "Not authenticated at ${current.url}: $body",
                        )
                        code == 403 -> throw LibroFmForbiddenException(
                            "Forbidden at ${current.url}: ${body.take(200)}",
                        )
                        code == 429 || code >= 500 -> {
                            lastError = LibroFmUnavailableException("HTTP $code at $originalUrl")
                            break // the outer attempt loop owns backoff + budget
                        }
                        else -> throw LibroFmUnavailableException("HTTP $code at $originalUrl")
                    }
                }
            } catch (e: LibroFmException) {
                if (e is LibroFmUnauthorizedException || e is LibroFmForbiddenException) throw e
                // Bot-gate pages are never retried into (design 5).
                if (e is BotGateException) throw e
                // 4xx (except 429) will not fix itself on retry.
                if (e.message?.startsWith("HTTP 4") == true && !e.message!!.startsWith("HTTP 429")) throw e
                lastError = e
            } catch (e: IOException) {
                lastError = LibroFmUnavailableException("Network failure at $originalUrl: ${e.message}")
            }
        }
        throw lastError ?: LibroFmUnavailableException("Request failed: $originalUrl")
    }

    /**
     * The website bot-gate shape (L0 fixture botgate_homepage_403.txt): an
     * HTML body where JSON was expected. Detected on 2xx too - a gated edge
     * answering 200-with-HTML is reported, never parsed and never bypassed.
     */
    private fun looksLikeBotGate(body: String): Boolean {
        val head = body.take(4000).lowercase()
        return head.contains("<!doctype html") || head.contains("<html")
    }

    sealed class LibroFmException(message: String) : IOException(message)

    /** A protection/edge gate (bot-gated HTML, 403 to non-browser UAs):
     *  reported, never retried into and never bypassed (design 5). */
    class BotGateException(message: String) : LibroFmException(message)

    /** Unavailability ladder: malformed, bot-gate, 429/5xx after retries, network. */
    class LibroFmUnavailableException(message: String) : LibroFmException(message)

    /** The session exists but is stale/expired: the ladder offers re-login. */
    class LibroFmUnauthorizedException(message: String) : LibroFmException(message)

    /** Forbidden: the bot-gate edge, or (on CDN hosts, L3) a stale signed URL. */
    class LibroFmForbiddenException(message: String) : LibroFmException(message)

    companion object {
        const val AUTHORIZATION = "Authorization"
        const val CREDENTIAL_PREFIX = "Bearer "
        /** Port-qualified authority the bearer may ever be sent to. */
        val ALLOWED_AUTHORITIES = setOf("libro.fm:443")
        /** Bearer attachment is scoped to API paths, not the whole host
         *  (design 7: /oauth/token is credential-free - it carries the
         *  password grant in its body). */
        const val API_PATH_PREFIX = "/api/"
        const val APP_VER = "7.38.2"
        const val DEVICE = "Pixel 8"
        const val OS_VER = "Android 34"
        const val MAX_RETRIES = 2
        const val RETRY_BACKOFF_MS = 1_500L
        const val MAX_REDIRECTS = 5
    }
}
