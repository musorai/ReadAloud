// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.yandex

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
 * HTTP session for the Yandex Books (ex-Bookmate) API - Yandex provider
 * design 5.
 *
 * Host rules (design 5, plan Y1.3):
 * - API calls go ONLY to [apiHosts] (`api.bookmate.yandex.net`,
 *   `books.yandex.ru`). The legacy `reader.bookmate.com` is Cloudflare-
 *   challenge-gated and is never requested; a challenge-shaped response from
 *   anywhere degrades to [YandexUnavailableException] (never retried into).
 * - **Redirect-safe credential attachment (plan R11):** redirects are
 *   followed MANUALLY, and a credential header ([CREDENTIAL_HEADER]) is
 *   attached only while the request stays on an allowed host. A 3xx to any
 *   other host is followed credential-free - the token can never leak to
 *   `audio.bookmate.ru` or anywhere else through a redirect. Y1 ships the
 *   mechanism; the token arrives in Y2.
 *
 * No global serial mutex (Knigavuhe finding 2 lesson): the API is JSON over
 * HTTPS with no anti-bot edge observed (Y0.9: 10 requests @ 1/s all 200).
 * Bounded retries with backoff on 429/5xx only; any other non-2xx raises.
 */
@Singleton
class YandexHttpClient internal constructor(
    client: OkHttpClient,
    private val allowedAuthorities: Set<String>,
) {

    /**
     * Every construction path enforces manual redirects (plan R11): OkHttp's
     * auto-follow copies custom headers cross-host, which would leak the
     * credential - see the class KDoc.
     */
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

    /** True while the request targets an API host allowed to carry credentials. */
    private fun isApiHost(url: okhttp3.HttpUrl): Boolean =
        "${url.host}:${url.port}" in allowedAuthorities

    /**
     * GET with bounded retries on 429/5xx (backoff 1.5s, 3s). Redirects are
     * followed manually with credential stripping (class KDoc); a challenge
     * body raises [YandexUnavailableException]; 401/403 raise
     * [YandexUnauthorizedException]/[YandexEntitlementException] so callers
     * can distinguish the entitlement ladder from unavailability.
     */
    suspend fun get(url: String, credentialHeader: String? = null): String =
        execute(Request.Builder().url(url).get(), url, credentialHeader)

    suspend fun postJson(url: String, body: String, credentialHeader: String? = null): String =
        execute(
            Request.Builder()
                .url(url)
                .post(body.toRequestBody("application/json".toMediaType())),
            url,
            credentialHeader,
        )

    private suspend fun execute(
        builder: Request.Builder,
        originalUrl: String,
        credentialHeader: String?,
    ): String = withContext(Dispatchers.IO) {
        var lastError: Exception? = null
        for (attempt in 0..MAX_RETRIES) {
            if (attempt > 0) delay(RETRY_BACKOFF_MS * attempt)
            try {
                var current = builder.build()
                var credentials = credentialHeader
                var hops = 0
                while (true) {
                    val request = current.newBuilder().apply {
                        header("Accept", "application/json")
                        header("User-Agent", USER_AGENT)
                        // Credential header attached ONLY on allowed hosts; a
                        // redirect hop to any other host re-issues without it
                        // (plan R11 - the token can never leak via a redirect).
                        if (credentials != null && isApiHost(current.url)) {
                            header(CREDENTIAL_HEADER, credentials)
                        }
                    }.build()
                    val response = client.newCall(request).execute()
                    response.use { resp ->
                        val code = resp.code
                        val location = resp.header("Location")
                        if (code in 300..399 && location != null) {
                            if (++hops > MAX_REDIRECTS) {
                                throw YandexUnavailableException("Redirect loop at $originalUrl")
                            }
                            val next = current.url.resolve(location)
                                ?: throw YandexUnavailableException("Unresolvable redirect at $originalUrl")
                            // Follow the redirect credential-free unless the new
                            // host is an allowed API host again.
                            credentials = if (isApiHost(next)) credentials else null
                            current = Request.Builder().url(next).get().build()
                            return@use
                        }
                        val body = resp.body?.string() ?: ""
                        when {
                            code in 200..299 -> {
                                if (looksLikeChallenge(body)) {
                                    throw ChallengeException(
                                        "Challenge page at ${current.url} (protection is never bypassed)",
                                    )
                                }
                                return@withContext body
                            }
                            code == 401 -> throw YandexUnauthorizedException(
                                "Not authenticated at ${current.url}: $body",
                            )
                            code == 403 -> throw YandexEntitlementException(
                                "Not entitled at ${current.url}: $body",
                            )
                            code == 429 || code >= 500 -> {
                                lastError = YandexUnavailableException("HTTP $code at $originalUrl")
                            }
                            else -> throw YandexUnavailableException("HTTP $code at $originalUrl")
                        }
                    }
                    if (lastError is YandexUnavailableException &&
                        lastError!!.message?.startsWith("HTTP 4") == true &&
                        !lastError!!.message!!.startsWith("HTTP 429")
                    ) {
                        throw lastError!!
                    }
                }
            } catch (e: YandexException) {
                if (e is YandexUnauthorizedException || e is YandexEntitlementException) throw e
                // Challenges are never retried into (design 13; plan Y1.3).
                if (e is ChallengeException) throw e
                // 4xx (except 429) will not fix itself on retry (Knigavuhe R17 pattern)
                if (e.message?.startsWith("HTTP 4") == true && !e.message!!.startsWith("HTTP 429")) throw e
                lastError = e
            } catch (e: IOException) {
                lastError = YandexUnavailableException("Network failure at $originalUrl: ${e.message}")
            }
        }
        throw lastError ?: YandexUnavailableException("Request failed: $originalUrl")
    }

    /** Cloudflare challenge markers (observed only on the legacy host; defensive). */
    private fun looksLikeChallenge(body: String): Boolean {
        val head = body.take(4000).lowercase()
        return head.contains("just a moment") || head.contains("challenges.cloudflare.com")
    }

    sealed class YandexException(message: String) : IOException(message)

    /**
     * A protection/edge challenge (Cloudflare "Just a moment…"): reported,
     * never retried into and never bypassed (design 13; plan Y1.3).
     */
    class ChallengeException(message: String) : YandexException(message)

    /** Unavailability ladder: malformed, challenge, 429/5xx after retries, network. */
    class YandexUnavailableException(message: String) : YandexException(message)

    /** The session exists but is stale/expired: the ladder offers re-login. */
    class YandexUnauthorizedException(message: String) : YandexException(message)

    /** Authenticated but not entitled to this content: the paywall row, never an error. */
    class YandexEntitlementException(message: String) : YandexException(message)

    companion object {
        const val CREDENTIAL_HEADER = "Auth-Token"
        /** Port-qualified authorities the credential header may ever be sent to. */
        val ALLOWED_AUTHORITIES = setOf("api.bookmate.yandex.net:443", "books.yandex.ru:443")
        private const val USER_AGENT =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        const val MAX_RETRIES = 2
        const val RETRY_BACKOFF_MS = 1_500L
        const val MAX_REDIRECTS = 5
    }
}
