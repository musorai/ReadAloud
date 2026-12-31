// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.litres

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * HTTP session for the Litres web API - LITRES_PROVIDER_DESIGN 5/7, plan
 * LI1.3. **Two request policies, one host family** (the design review's
 * blocker 2):
 *
 * - The **anonymous client** ([getAnonymous]) is structurally cookie-free
 *   (`CookieJar.NO_COOKIES`): search, reviews, trial, covers and
 *   anonymous-tier metadata/files are credential-free BY CONSTRUCTION,
 *   signed-in or not.
 * - The **session client** ([getEntitled]) carries the
 *   [LitresCookieStore] jar and is used ONLY where entitlement requires it
 *   (entitled-tier metadata confirmation, chapter audio). Redirects are
 *   followed MANUALLY and a 3xx to another authority is NEVER followed with
 *   cookies - a login redirect surfaces as [LitresUnauthorizedException]
 *   instead of being replayed against a login page (the failure matrix,
 *   design 7; today's generic worker would retry a 200 HTML portal).
 *
 * No global serial mutex (the Knigavuhe finding-2 lesson). Bounded retries
 * with backoff on 429/5xx only; any other non-2xx raises. An HTML body where
 * JSON was expected raises [LitresUnavailableException] (a challenge-shaped
 * edge is reported, never parsed and never bypassed).
 */
@Singleton
class LitresHttpClient @Inject constructor(
    private val cookieStore: LitresCookieStore,
) {

    private val base = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    /** Structurally credential-free: NO_COOKIES stores and sends nothing. */
    private val anonymousClient: OkHttpClient = base.newBuilder()
        .cookieJar(CookieJar.NO_COOKIES)
        .build()

    /**
     * The session credential is the **`session-id` HEADER** (LI0.4: the SPA
     * sends `session-id: {data.sid from login}` on every API call - cookies
     * alone answer 401). The interceptor reads the SID cookie from the jar
     * (its value IS the login response's sid) and attaches it to foundation
     * API requests on the litres.ru hosts.
     */
    private val sessionIdInterceptor = okhttp3.Interceptor { chain ->
        val request = chain.request()
        val host = request.url.host
        val isFoundationApi = host.endsWith("litres.ru") &&
            request.url.encodedPath.startsWith("/foundation/")
        if (!isFoundationApi) return@Interceptor chain.proceed(request)
        val sid = cookieStore.sidValue()
        val withSession = if (sid != null) {
            request.newBuilder().header("session-id", sid).build()
        } else {
            request
        }
        chain.proceed(withSession)
    }

    private val sessionClient: OkHttpClient = base.newBuilder()
        .followRedirects(false)
        .cookieJar(object : CookieJar {
            override fun saveFromResponse(url: okhttp3.HttpUrl, cookies: List<Cookie>) {
                cookieStore.saveFromResponse(url, cookies)
            }

            override fun loadForRequest(url: okhttp3.HttpUrl): List<Cookie> =
                cookieStore.loadForRequest(url)
        })
        .addInterceptor(sessionIdInterceptor)
        .build()

    /**
     * The PLAYER's client (plan LI3.2/LI5.1): the session client plus an
     * interceptor that RESOLVES chapter-link URLs - a request to the link
     * endpoint (`.../arts/files/{fileId}/link`) fetches the JSON envelope and
     * is rewritten to the signed `content.litres.ru` URL (LI0.4: ~19-min
     * TTL, Range 206). Range headers pass through the rewrite; the signed
     * fetch carries no credentials (the signature IS the authorization).
     * A 401/403 on the link fetch surfaces as
     * [LitresUnauthorizedException] -> the player's re-login affordance.
     */
    val mediaClient: OkHttpClient by lazy {
        sessionClient.newBuilder()
            .addInterceptor(linkResolvingInterceptor)
            .build()
    }

    /**
     * Rewrites a chapter-link request (`.../arts/files/{fileId}/link`) into
     * the signed `content.litres.ru` URL the endpoint returns (LI0.4:
     * ~19-min TTL, Range 206 on the signed host). The link fetch carries
     * the session credential; the signed fetch carries none - the
     * signature IS the authorization. A 401/403 on the link fetch is the
     * stale-session shape -> [LitresUnauthorizedException].
     */
    private val linkResolvingInterceptor = okhttp3.Interceptor { chain ->
        val request = chain.request()
        // The path shape is unique to the chapter-link endpoint (production
        // scoping: litres.ru hosts; tests: the MockWebServer host - hence
        // the path check, not a host check).
        val isLinkFetch = request.url.encodedPath.contains("/arts/files/") &&
            request.url.encodedPath.endsWith("/link")
        if (!isLinkFetch) {
            return@Interceptor chain.proceed(request)
        }
        val linkRequest = request.newBuilder()
            .header("Accept", "application/json")
            .removeHeader("Range")
            .build()
        val response = chain.proceed(linkRequest)
        val body = try {
            response.body?.string() ?: ""
        } finally {
            response.close()
        }
        if (response.code == 401 || response.code == 403) {
            throw LitresUnauthorizedException(
                "Link fetch ${response.code} at ${request.url} - session no longer valid",
            )
        }
        if (response.code != 200) {
            throw LitresUnavailableException(
                "Link fetch ${response.code} at ${request.url}",
            )
        }
        val link = Regex("\"link\"\\s*:\\s*\"([^\"]+)\"").find(body)?.groupValues?.getOrNull(1)
            ?: throw LitresUnavailableException(
                "Link response without a link at ${request.url}",
            )
        val signed = link.toHttpUrlOrNull()
            ?: throw LitresUnavailableException("Unresolvable signed link")
        val rewritten = request.newBuilder()
            .url(signed)
            .header("Accept", "*/*")
            .build()
        chain.proceed(rewritten)
    }

    /** Anonymous GET: search, reviews, trial, covers, anonymous metadata. */
    suspend fun getAnonymous(url: String, range: String? = null): String =
        execute(anonymousClient, request(url, range), url)

    /**
     * Entitled GET with the session cookie jar. Redirects are followed
     * manually with cookie stripping (class KDoc); a cross-authority or
     * same-host login redirect raises [LitresUnauthorizedException].
     */
    suspend fun getEntitled(url: String, range: String? = null): String =
        execute(sessionClient, request(url, range), url, entitled = true)

    private fun request(url: String, range: String?): Request.Builder =
        Request.Builder().url(url).get().apply {
            header("Accept", "*/*")
            header("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.8")
            range?.let { header("Range", it) }
        }

    private suspend fun execute(
        client: OkHttpClient,
        builder: Request.Builder,
        originalUrl: String,
        entitled: Boolean = false,
    ): String = withContext(Dispatchers.IO) {
        var lastError: Exception? = null
        for (attempt in 0..MAX_RETRIES) {
            if (attempt > 0) delay(RETRY_BACKOFF_MS * attempt)
            try {
                var current = builder.build()
                while (true) {
                    val response = client.newCall(current).execute()
                    val code = response.code
                    val location = response.header("Location")
                    val body = try {
                        response.body?.string() ?: ""
                    } finally {
                        response.close()
                    }
                    when {
                        entitled && code in 300..399 && location != null -> {
                            // Manual redirect (LI5.2's failure matrix): a
                            // SAME-authority redirect is followed WITH the
                            // session credential; a CROSS-authority redirect
                            // is the login-redirect shape - never followed,
                            // surfaced as Unauthorized (the review's finding
                            // 4: a 200-HTML portal must never be replayed).
                            val next = current.url.resolve(location)
                                ?: throw LitresUnavailableException(
                                    "Unresolvable redirect at ${current.url}",
                                )
                            if (next.host != current.url.host) {
                                throw LitresUnauthorizedException(
                                    "Cross-authority redirect to $next - session no longer valid",
                                )
                            }
                            current = builder.url(next)
                                .header("Accept", "application/json")
                                .build()
                            continue
                        }
                        code in 200..299 -> {
                            if (looksLikeHtml(body)) {
                                throw LitresUnavailableException(
                                    "HTML where JSON was expected at ${current.url} " +
                                        "(a challenge edge is reported, never bypassed)",
                                )
                            }
                            return@withContext body
                        }
                        code == 401 || code == 403 -> throw if (entitled) {
                            LitresUnauthorizedException("HTTP $code at ${current.url}")
                        } else {
                            LitresForbiddenException("HTTP $code at ${current.url}")
                        }
                        code == 429 || code >= 500 -> {
                            lastError = LitresUnavailableException("HTTP $code at $originalUrl")
                            break // the outer attempt loop owns backoff + budget
                        }
                        else -> throw LitresUnavailableException("HTTP $code at $originalUrl")
                    }
                }
            } catch (e: LitresException) {
                if (e is LitresUnauthorizedException || e is LitresForbiddenException) throw e
                // 4xx (except 429) will not fix itself on retry.
                if (e.message?.startsWith("HTTP 4") == true && !e.message!!.startsWith("HTTP 429")) throw e
                lastError = e
            } catch (e: IOException) {
                lastError = LitresUnavailableException("Network failure at $originalUrl: ${e.message}")
            }
        }
        throw lastError ?: LitresUnavailableException("Request failed: $originalUrl")
    }

    /** JSON endpoints only; an HTML body is an edge gate, never parsed. */
    private fun looksLikeHtml(body: String): Boolean {
        val head = body.take(4000).lowercase()
        return head.contains("<!doctype html") || head.contains("<html")
    }

    sealed class LitresException(message: String) : IOException(message)

    /** Unavailability ladder: malformed, HTML/challenge, 429/5xx after retries, network. */
    class LitresUnavailableException(message: String) : LitresException(message)

    /** The session exists but is stale/expired: the ladder offers re-login.
     *  Also raised for entitled-path 401/403 (the entitlement boundary). */
    class LitresUnauthorizedException(message: String) : LitresException(message)

    /** Forbidden on an ANONYMOUS path (never expected - reported, not retried). */
    class LitresForbiddenException(message: String) : LitresException(message)

    companion object {
        const val MAX_RETRIES = 2
        const val RETRY_BACKOFF_MS = 1_500L
    }
}
