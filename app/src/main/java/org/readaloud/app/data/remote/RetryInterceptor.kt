package org.readaloud.app.data.remote

import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import kotlin.math.min

/**
 * Retries failed requests with exponential backoff (Task 2.2): max 3 attempts total,
 * delays 1s, 2s, 4s. Retries only on IOException and HTTP 5xx; 4xx (including the
 * LibriVox 404 empty-result) passes through immediately.
 */
class RetryInterceptor(
    private val maxAttempts: Int = 3,
    private val baseDelayMillis: Long = 1000,
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        var lastResponse: Response? = null
        var lastException: IOException? = null

        for (attempt in 0 until maxAttempts) {
            if (attempt > 0) {
                Thread.sleep(min(baseDelayMillis * (1L shl (attempt - 1)), MAX_DELAY_MILLIS))
            }
            try {
                val response = chain.proceed(chain.request())
                if (response.code in 500..599 && attempt < maxAttempts - 1) {
                    response.close()
                    continue
                }
                return response
            } catch (e: IOException) {
                lastException = e
            }
        }

        lastException?.let { throw it }
        return lastResponse ?: throw IOException("Request failed after $maxAttempts attempts")
    }

    private companion object {
        const val MAX_DELAY_MILLIS = 4000L
    }
}