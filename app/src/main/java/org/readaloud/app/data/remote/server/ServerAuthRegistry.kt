// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.server

import javax.inject.Inject
import okhttp3.HttpUrl

/**
 * Canonical credential scope for a user-configured server.
 *
 * A remote server id is not an authorization boundary: credentials are limited
 * to the exact scheme, canonical host, effective port and segment-aware base
 * path of the configured URL. URL userInfo is never accepted as a credential
 * carrier.
 */
class ServerAuthRegistry @Inject constructor() {
    fun matches(baseUrl: HttpUrl?, requestUrl: HttpUrl): Boolean {
        if (baseUrl == null || baseUrl.hasUserInfo || requestUrl.hasUserInfo) return false
        if (baseUrl.scheme != requestUrl.scheme || baseUrl.port != requestUrl.port) return false
        if (baseUrl.canonicalHost != requestUrl.canonicalHost) return false

        val basePath = baseUrl.encodedPath.let { if (it.endsWith('/')) it else "$it/" }
        val requestPath = requestUrl.encodedPath
        return requestPath.startsWith(basePath) || requestPath == basePath.dropLast(1)
    }

    private val HttpUrl.hasUserInfo: Boolean get() = username.isNotEmpty() || password.isNotEmpty()
    private val HttpUrl.canonicalHost: String get() = host.lowercase().removeSuffix(".")
}
