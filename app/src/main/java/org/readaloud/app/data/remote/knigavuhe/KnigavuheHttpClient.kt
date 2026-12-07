package org.readaloud.app.data.remote.knigavuhe

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * HTTP session for knigavuhe.org (Книга в Ухе), Knigavuhe provider design 5.
 *
 * The site sits behind DDoS-Guard: cookies are persisted per host, requests
 * carry a realistic browser User-Agent, and protection responses (403/503,
 * challenge pages) are reported as [KnigavuheException] - the integration
 * NEVER bypasses protection (design 3/5). HEAD is not used (the edge answers
 * 501; verified 2026-12-07).
 *
 * Throttling (review finding 2): unlike AknigaHttpClient's global serial
 * 2s-gap mutex, validation-heavy paths use [fetchHtmlBatch] - a concurrency-
 * capped parallel fetcher. Sequential browsing paths add a small courtesy
 * gap. The budget constants are asserted by the K4 request-budget test.
 */
@Singleton
class KnigavuheHttpClient internal constructor(
    internal val baseUrl: String,
) {

    @Inject
    constructor() : this(BASE_URL)

    private val cookieStore = ConcurrentHashMap<String, MutableList<Cookie>>()

    private val cookieJar = object : CookieJar {
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            cookieStore.getOrPut(url.host) { mutableListOf() }.apply {
                removeAll { old -> cookies.any { it.name == old.name } }
                addAll(cookies)
            }
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> =
            cookieStore[url.host]?.filter { it.expiresAt > System.currentTimeMillis() } ?: emptyList()
    }

    private val client: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(cookieJar)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    /** One GET with bounded retries on 429/5xx (backoff 1.5s, 3s). */
    suspend fun fetchHtml(url: String, referer: String = BASE_URL): String =
        withContext(kotlinx.coroutines.Dispatchers.IO) {
            var lastError: KnigavuheException? = null
            for (attempt in 0..MAX_RETRIES) {
                if (attempt > 0) delay(RETRY_BACKOFF_MS * attempt)
                try {
                    val request = Request.Builder()
                        .url(url)
                        .header("User-Agent", USER_AGENT)
                        .header("Accept", "text/html,application/xhtml+xml")
                        .header("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.8")
                        .header("Referer", referer)
                        .build()
                    client.newCall(request).execute().use { response ->
                        val body = response.body?.string() ?: ""
                        val code = response.code
                        if (code == 200) {
                            if (looksLikeChallenge(body)) {
                                throw KnigavuheException("DDoS-Guard challenge page at $url")
                            }
                            return@withContext body
                        }
                        if (code == 429 || code >= 500) {
                            lastError = KnigavuheException("HTTP $code at $url")
                            continue // retry with backoff
                        }
                        // 403/404/etc: protection or a real miss - report, never bypass.
                        throw KnigavuheException("HTTP $code at $url")
                    }
                } catch (e: KnigavuheException) {
                    if (e.message?.startsWith("HTTP 4") == true && !e.message!!.startsWith("HTTP 429")) throw e
                    lastError = e
                } catch (e: java.io.IOException) {
                    lastError = KnigavuheException("Network failure at $url: ${e.message}")
                }
            }
            throw lastError ?: KnigavuheException("Request failed: $url")
        }

    /**
     * Concurrency-capped parallel fetch (review finding 2): up to
     * [maxParallel] in flight, each with the retry policy above. Failures
     * map to null so callers can report partial coverage honestly.
     */
    suspend fun fetchHtmlBatch(
        urls: Collection<String>,
        maxParallel: Int = MAX_PARALLEL,
    ): Map<String, String?> = coroutineScope {
        val semaphore = Semaphore(maxParallel)
        urls.distinct().map { url ->
            async {
                url to semaphore.withPermit {
                    runCatching { fetchHtml(url) }.getOrNull()
                }
            }
        }.awaitAll().toMap()
    }

    /** Drops persisted DDoS-Guard cookies after a blocked response. */
    fun invalidateSession() {
        cookieStore.clear()
    }

    /** DDoS-Guard interstitial markers; none observed in the 2026-12-07 session. */
    private fun looksLikeChallenge(body: String): Boolean {
        val head = body.take(4000).lowercase()
        return head.contains("__ddg") &&
            (head.contains("checking your browser") || head.contains("challenge"))
    }

    class KnigavuheException(message: String) : Exception(message)

    companion object {
        const val BASE_URL = "https://knigavuhe.org"
        private const val USER_AGENT =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        const val MAX_RETRIES = 2
        const val RETRY_BACKOFF_MS = 1_500L
        /** Validation fetches: bounded concurrency, not a serial gap (finding 2). */
        const val MAX_PARALLEL = 5
    }
}