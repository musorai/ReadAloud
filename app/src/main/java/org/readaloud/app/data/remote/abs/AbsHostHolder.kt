// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.abs

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Base [HttpUrl] of the configured Audiobookshelf server, stored in the
 * normalised form derived from `AbsClient.normalize` (trimmed, lower-case host,
 * explicit port and path with trailing slash) — plan F3.2, finding H9.
 *
 * The auth interceptor and the download worker match a request against this
 * base on scheme, host, port AND path prefix, so the Bearer token is attached
 * only to requests aimed at the user's own server and never leaks to
 * LibriVox/archive.org/akniga or to a neighbour port/scheme.
 */
@Singleton
class AbsHostHolder @Inject constructor() {
    private val _host = MutableStateFlow<HttpUrl?>(null)
    val host: StateFlow<HttpUrl?> = _host.asStateFlow()

    fun set(url: String?) {
        _host.value = url
            ?.let { AbsUrls.normalize(it) }
            ?.takeIf { it.isNotEmpty() }
            ?.toHttpUrlOrNull()
    }

    /** Restores an already-normalized base (connect-failure rollback, F3.8). */
    internal fun setNormalized(url: HttpUrl?) {
        _host.value = url
    }

    /**
     * True when [url] lives under the stored server: same scheme, host, port
     * and path prefix. Null (not configured) never matches.
     */
    fun matches(url: HttpUrl?): Boolean {
        val base = _host.value ?: return false
        if (url == null) return false
        return url.scheme == base.scheme &&
            url.host == base.host &&
            url.port == base.port &&
            url.encodedPath.startsWith(base.encodedPath)
    }
}
