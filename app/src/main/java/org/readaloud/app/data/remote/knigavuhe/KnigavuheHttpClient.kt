// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.knigavuhe

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.readaloud.app.data.remote.ScraperCookieJar
import org.readaloud.app.util.await
import org.readaloud.app.util.catching
import java.util.concurrent.TimeUnit

/**
 * HTTP session for knigavuhe.org (Книга в Ухе), Knigavuhe provider design 5.
 *
 * The site sits behind DDoS-Guard: cookies are persisted per host (the client's
 * OWN [ScraperCookieJar] instance - review remediation F5.5, never shared with
 * the akniga client, so invalidating one site's session cannot clear the
 * other's DDoS-Guard cookies), requests carry a realistic browser User-Agent,
 * and protection responses are reported as TYPED [KnigavuheException]s - the
 * integration NEVER bypasses protection (design 3/5). HEAD is not used (the
 * edge answers 501; verified 2026-12-07).
 *
 * Retry policy (review remediation F5.6/H27): only transient answers (429, 5xx,
 * network failures) retry with backoff. A challenge or another protection
 * answer throws its typed exception on the FIRST attempt - no retry loop ever
 * runs against the edge.
 *
 * Throttling (review finding 2): unlike AknigaHttpClient's global serial
 * 2s-gap mutex, validation-heavy paths use [fetchHtmlBatch] - a concurrency-
 * capped parallel fetcher. Sequential browsing paths add a small courtesy
 * gap. The budget constants are asserted by the K4 request-budget test.
 *
 * Cancellation (review remediation F5.2): requests run through `Call.await()`
 * with a per-call timeout ([call.timeout]); there is no client-wide
 * callTimeout. Cancelling the calling coroutine cancels the OkHttp call.
 */
@Singleton
class KnigavuheHttpClient internal constructor(
    internal val baseUrl: String,
    base: OkHttpClient,
    /** Test seam: the per-call timeout the helper sets on every call. */
    private val callTimeoutMs: Long = CALL_TIMEOUT_MS,
) {

    @Inject
    constructor(base: OkHttpClient) : this(BASE_URL, base)

    private val cookieJar = ScraperCookieJar()

    /** Exposed (internal) for the F6.6 client-graph test. */
    internal val client: OkHttpClient = base.newBuilder()
        // F6.6: derived from the bare base client (shared pool/dispatcher),
        // with THIS site's own cookie jar (never shared with akniga - F5.5).
        // No shared RetryInterceptor and no ReadAloud UA; the browser UA goes
        // on every request individually.
        .cookieJar(cookieJar)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    /**
     * One GET with bounded retries on 429/5xx (backoff 1.5s, 3s).
     *
     * [batchCalls] (review round 3, M2): the SET of the ONE batch this call
     * belongs to, so a challenge can close exactly that batch's sockets.
     * Calls made OUTSIDE a batch pass null and are never cancelled by any
     * batch - a challenge in a listing batch must not kill a concurrent
     * details fetch on another screen.
     */
    suspend fun fetchHtml(
        url: String,
        referer: String = BASE_URL,
        batchCalls: MutableSet<okhttp3.Call>? = null,
    ): String =
        withContext(kotlinx.coroutines.Dispatchers.IO) {
            var lastError: KnigavuheException? = null
            for (attempt in 0..MAX_RETRIES) {
                if (attempt > 0) delay(RETRY_BACKOFF_MS * attempt)
                val call = newCall(request(url, referer))
                batchCalls?.add(call)
                try {
                    call.await().use { response ->
                        // The body read is BLOCKING: only a cancelled call
                        // (closed socket) unblocks it - see the batch's
                        // challenge path (review round 2, item 14).
                        val body = response.body?.string() ?: ""
                        val code = response.code
                        if (code == 200) {
                            if (looksLikeChallenge(body)) {
                                // Typed and final: a challenge is never retried
                                // (review remediation F5.6).
                                throw KnigavuheChallengeException("DDoS-Guard challenge page at $url")
                            }
                            return@withContext body
                        }
                        if (code == 429 || code >= 500) {
                            lastError = KnigavuheException("HTTP $code at $url")
                            // continue the retry loop
                        }
                        // 403/404/etc: protection or a real miss - typed,
                        // reported, never retried (F5.6).
                        else {
                            throw KnigavuheProtectionException("HTTP $code at $url")
                        }
                    }
                } catch (e: KnigavuheChallengeException) {
                    throw e
                } catch (e: KnigavuheProtectionException) {
                    throw e
                } catch (e: KnigavuheException) {
                    lastError = e
                } catch (e: java.io.IOException) {
                    lastError = KnigavuheException("Network failure at $url: ${e.message}")
                } finally {
                    batchCalls?.remove(call)
                }
            }
            throw lastError ?: KnigavuheException("Request failed: $url")
        }

    private fun request(url: String, referer: String): Request =
        Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml")
            .header("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.8")
            .header("Referer", referer)
            .build()

    /** Per-call timeout (review remediation F5.2); no client-wide callTimeout. */
    private fun newCall(request: Request): okhttp3.Call =
        client.newCall(request).apply {
            timeout().timeout(callTimeoutMs, TimeUnit.MILLISECONDS)
        }

    /**
     * Concurrency-capped parallel fetch (review finding 2): up to
     * [maxParallel] in flight, each with the retry policy above. Failures
     * map to null so callers can report partial coverage honestly.
     *
     * Review fixes 14 (a challenge cancels the rest of the batch: the edge is
     * blocking us - hammering on invites a block) and F5-review 1 (the batch
     * respects [deadlineAt]: when the budget runs out the results collected
     * SO FAR are returned, the never-attempted URLs are simply absent - the
     * caller marks them incomplete, never "all failed").
     */
    suspend fun fetchHtmlBatch(
        urls: Collection<String>,
        maxParallel: Int = MAX_PARALLEL,
        deadlineAt: Long? = null,
    ): Map<String, String> {
        val results = java.util.concurrent.ConcurrentHashMap<String, String>()
        val remaining = deadlineAt?.let { it - System.currentTimeMillis() }?.coerceAtLeast(0L)
        // Review round 3, M2: the cancellable calls of THIS batch - and ONLY
        // this batch's. (The OkHttp dispatcher stops tracking calls once
        // their headers arrive, so the batch keeps its own set.)
        val batchCalls: MutableSet<okhttp3.Call> =
            java.util.concurrent.ConcurrentHashMap.newKeySet()
        try {
            kotlinx.coroutines.withTimeoutOrNull(remaining ?: Long.MAX_VALUE) {
                kotlinx.coroutines.coroutineScope {
                    val semaphore = Semaphore(maxParallel)
                    urls.distinct().forEach { url ->
                        launch {
                            semaphore.withPermit {
                                try {
                                    // Review round 4, item 2: the call joins
                                    // THIS batch's cancellable set - without
                                    // it the set stays empty and the challenge
                                    // cancels nothing.
                                    results[url] = fetchHtml(url, batchCalls = batchCalls)
                                } catch (e: KnigavuheChallengeException) {
                                    // A protection answer cancels the WHOLE
                                    // batch (review fix 14). Coroutine
                                    // cancellation cannot interrupt a sibling's
                                    // BLOCKING body read, and the dispatcher
                                    // stopped tracking these calls when their
                                    // HEADERS arrived - so THIS batch's calls
                                    // are cancelled here: cancel() closes the
                                    // sockets and the blocked reads fail at
                                    // once. Calls outside the batch are
                                    // untouched (review round 3, M2).
                                    batchCalls.forEach { it.cancel() }
                                    batchCalls.clear()
                                    throw e
                                } catch (_: KnigavuheException) {
                                    results[url] = "" // attempted, failed (ConcurrentHashMap allows no nulls)
                                } catch (_: java.io.IOException) {
                                    results[url] = ""
                                }
                            }
                        }
                    }
                }
            }
        } catch (e: KnigavuheChallengeException) {
            throw e
        }
        return results // whatever arrived within the budget; absent key = never attempted
    }

    /** Drops persisted DDoS-Guard cookies for THIS site only. */
    fun invalidateSession() {
        cookieJar.clear()
    }

    /** DDoS-Guard interstitial markers; none observed in the 2026-12-07 session. */
    private fun looksLikeChallenge(body: String): Boolean {
        val head = body.take(4000).lowercase()
        return head.contains("__ddg") &&
            (head.contains("checking your browser") || head.contains("challenge"))
    }

    open class KnigavuheException(message: String) : Exception(message)

    /** A DDoS-Guard interstitial: reported, never retried, never bypassed. */
    class KnigavuheChallengeException(message: String) : KnigavuheException(message)

    /** A protection/real-miss 4xx answer: reported immediately, never retried. */
    class KnigavuheProtectionException(message: String) : KnigavuheException(message)

    companion object {
        const val BASE_URL = "https://knigavuhe.org"
        private const val USER_AGENT =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        const val MAX_RETRIES = 2
        const val RETRY_BACKOFF_MS = 1_500L
        /** Validation fetches: bounded concurrency, not a serial gap (finding 2). */
        const val MAX_PARALLEL = 5
        /** Per-call wall bound (review remediation F5.2). */
        private const val CALL_TIMEOUT_MS = 20_000L
    }
}
