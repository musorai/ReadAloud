// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.abs

import javax.inject.Inject
import javax.inject.Singleton
import okhttp3.Interceptor
import okhttp3.Response
import org.readaloud.app.data.remote.server.ServerAuthRegistry

/**
 * Attaches the stored JWT as a Bearer header, but only for requests aimed at the
 * configured Audiobookshelf host; the token must never reach other hosts.
 */
@Singleton
class AbsAuthInterceptor @Inject constructor(
    private val tokenHolder: AbsTokenHolder,
    private val hostHolder: AbsHostHolder,
    private val authRegistry: ServerAuthRegistry = ServerAuthRegistry(),
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val token = tokenHolder.token.value
        val original = chain.request()
        val request = original.newBuilder()
            // ABS uses a Bearer token, not ambient cookies. Removing a supplied
            // Cookie here also prevents OkHttp's redirect follow-up from
            // copying it to a different authority, where application
            // interceptors are not invoked again.
            .removeHeader("Cookie")
        if (authRegistry.matches(hostHolder.host.value, original.url)) {
            if (!token.isNullOrBlank()) request.header("Authorization", "Bearer $token")
        } else {
            request.removeHeader("Authorization")
        }
        return chain.proceed(request.build())
    }
}