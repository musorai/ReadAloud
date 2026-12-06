package org.readaloud.app.data.remote.abs

import javax.inject.Inject
import javax.inject.Singleton
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Attaches the stored JWT as a Bearer header, but only for requests aimed at the
 * configured Audiobookshelf host; the token must never reach other hosts.
 */
@Singleton
class AbsAuthInterceptor @Inject constructor(
    private val tokenHolder: AbsTokenHolder,
    private val hostHolder: AbsHostHolder,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val token = tokenHolder.token.value
        val request = chain.request().newBuilder()
        val absHost = hostHolder.host.value
        if (!token.isNullOrBlank() && absHost != null && chain.request().url.host == absHost) {
            request.header("Authorization", "Bearer $token")
        }
        return chain.proceed(request.build())
    }
}