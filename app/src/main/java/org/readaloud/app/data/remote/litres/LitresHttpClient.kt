package org.readaloud.app.data.remote.litres

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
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

    private val sessionClient: OkHttpClient = base.newBuilder()
        .followRedirects(false)
        .cookieJar(object : CookieJar {
            override fun saveFromResponse(url: okhttp3.HttpUrl, cookies: List<Cookie>) {
                cookieStore.saveFromResponse(url, cookies)
            }

            override fun loadForRequest(url: okhttp3.HttpUrl): List<Cookie> =
                cookieStore.loadForRequest(url)
        })
        .build()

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
                            // Manual redirect: the cookie jar never attaches to
                            // the next hop here - a login redirect IS the stale
                            // -session shape, whatever the target authority.
                            throw LitresUnauthorizedException(
                                "Redirect to $location at ${current.url} - session no longer valid",
                            )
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
