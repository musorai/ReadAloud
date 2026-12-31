// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote

import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import kotlin.math.min

/**
 * A rate-limit answer (HTTP 429) that was not retried to success: a typed
 * failure the UI names (review remediation M2/F6.6). An [IOException], so
 * existing network-error surfaces keep working; screens that want to
 * distinguish it check the type. [retryAfterSeconds] carries the server's
 * requested wait when it sent one.
 */
class RateLimitException(val retryAfterSeconds: Long? = null) :
    IOException("rate limited by the server${retryAfterSeconds?.let { " (retry after ${it}s)" } ?: ""}")

/**
 * Retries failed requests on the API client only (review remediation M1/M2,
 * F6.6): max 3 attempts total, delays 1s, 2s, 4s (capped). Retries on
 * IOException, HTTP 5xx, and HTTP 429 with a bounded Retry-After; other 4xx
 * (including the LibriVox 404 empty-result) pass through immediately.
 *
 * Rules the review required:
 * - A CANCELLED call never retries: `chain.call().isCanceled()` is checked
 *   before every attempt, and the loop reports the last failure at once
 *   instead of issuing another request behind the user's back.
 * - Only GET and HEAD are retried - for RESPONSES (non-retryable answers
 *   pass through) and for FAILURES alike: a repeated POST could duplicate a
 *   side effect, so its failure surfaces immediately (review round 2, item
 *   6).
 * - 429 honours Retry-After (delta-seconds form; anything else falls back to
 *   the base delay), bounded by [maxRetryAfterSeconds]: a "retry in 4 hours"
 *   answer fails fast with [RateLimitException] instead of parking a thread.
 *   The Retry-After wait REPLACES the next backoff sleep, never stacks with
 *   it (review round 2, item 7).
 * - A retryable RESPONSE body is closed before retrying, so the connection
 *   returns to the pool instead of leaking.
 */
class RetryInterceptor(
    private val maxAttempts: Int = 3,
    private val baseDelayMillis: Long = 1000,
    private val maxRetryAfterSeconds: Long = 30,
    /** The wait primitive; overridable in tests so waits are observable. */
    private val sleeper: (Long) -> Unit = { Thread.sleep(it) },
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val retryableMethod = request.method == "GET" || request.method == "HEAD"
        var lastException: IOException? = null
        // True when the previous attempt ended in a Retry-After wait: that
        // wait replaces the backoff, so the next attempt starts immediately.
        var waitedOnRetryAfter = false

        for (attempt in 0 until maxAttempts) {
            if (chain.call().isCanceled()) {
                // M1: a cancelled call (user backed out, scope torn down) is
                // finished work - no further attempts, no backoff sleep.
                lastException?.let { throw it }
                throw IOException("Canceled")
            }
            if (attempt > 0 && !waitedOnRetryAfter) {
                sleepQuietly(backoffDelay(attempt))
            }
            waitedOnRetryAfter = false
            val response = try {
                chain.proceed(request)
            } catch (e: IOException) {
                if (!retryableMethod) throw e // a POST/PUT failure is final (review item 6)
                lastException = e
                continue
            }

            val willRetry = retryableMethod && attempt < maxAttempts - 1
            when {
                response.code == 429 -> {
                    val retryAfter = parseRetryAfter(response.header("Retry-After"))
                    response.close() // release the connection before any wait
                    if (retryAfter != null && retryAfter > maxRetryAfterSeconds) {
                        // Bounded: an hours-long backoff is a refusal, not a
                        // pause - fail fast with the typed error.
                        throw RateLimitException(retryAfter)
                    }
                    if (willRetry) {
                        sleepQuietly(retryAfter?.times(1000) ?: baseDelayMillis)
                        waitedOnRetryAfter = true
                        lastException = RateLimitException(retryAfter)
                    } else {
                        throw RateLimitException(retryAfter)
                    }
                }

                response.code in 500..599 && willRetry -> {
                    response.close()
                    lastException = IOException("HTTP ${response.code}")
                }

                else -> return response
            }
        }

        throw lastException ?: IOException("Request failed after $maxAttempts attempts")
    }

    /** Exponential backoff for connection/5xx failures: 1s, 2s, 4s (capped). */
    private fun backoffDelay(attempt: Int): Long =
        min(baseDelayMillis * (1L shl (attempt - 1)), MAX_DELAY_MILLIS)

    /**
     * Retry-After in seconds, as delta-seconds (what archive.org and LibriVox
     * send). An HTTP-date or a garbage value returns null (the caller uses the
     * base delay) - no clock parsing needed for a personal-use app.
     */
    private fun parseRetryAfter(header: String?): Long? =
        header?.trim()?.toLongOrNull()?.takeIf { it >= 0 }

    /**
     * Backoff and Retry-After waits run on the interceptor's own thread (OkHttp
     * runs interceptors off the coroutine dispatcher). An interrupted wait is
     * reported by restoring the flag; a cancelled call short-circuits on the
     * next loop turn without another request.
     */
    private fun sleepQuietly(millis: Long) {
        try {
            sleeper(millis)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private companion object {
        const val MAX_DELAY_MILLIS = 4000L
    }
}
