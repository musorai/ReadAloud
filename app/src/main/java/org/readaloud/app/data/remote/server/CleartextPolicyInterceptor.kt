// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.server

import java.io.IOException
import java.net.InetAddress
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Blocks accidental public HTTP while allowing a confirmed, in-scope private
 * server. Loopback remains available to the local MockWebServer test substrate.
 * The platform base config stays permissive because runtime user hosts cannot
 * be enumerated in XML; this application interceptor supplies the policy.
 */
class CleartextPolicyInterceptor(
    private val isExplicitlyConfiguredScope: (HttpUrl) -> Boolean = { false },
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val url = chain.request().url
        if (url.scheme == "http" && !isAllowedCleartext(url)) {
            throw IOException("Cleartext HTTP is allowed only for an explicitly configured private server")
        }
        return chain.proceed(chain.request())
    }

    private fun isAllowedCleartext(url: HttpUrl): Boolean {
        val host = url.host.lowercase().removeSuffix(".")
        if (host == "localhost" || isLoopback(host)) return true
        return isPrivateOrLocal(host) && isExplicitlyConfiguredScope(url)
    }

    private fun isLoopback(host: String): Boolean {
        val ipv4 = ipv4Bytes(host)
        if (ipv4 != null) return ipv4[0].toInt() == 127
        val ipv6 = literalAddress(host) ?: return false
        return ipv6.size == 16 && ipv6.copyOf(15).all { it == 0.toByte() } && ipv6[15] == 1.toByte()
    }

    private fun isPrivateOrLocal(host: String): Boolean {
        if (host.endsWith(".local")) return true
        ipv4Bytes(host)?.let { bytes ->
            val a = bytes[0].toInt() and 0xff
            val b = bytes[1].toInt() and 0xff
            return a == 10 ||
                (a == 172 && b in 16..31) ||
                (a == 192 && b == 168) ||
                (a == 169 && b == 254) ||
                (a == 100 && b in 64..127)
        }
        val ipv6 = literalAddress(host) ?: return false
        if (ipv6.size != 16) return false
        val first = ipv6[0].toInt() and 0xff
        val second = ipv6[1].toInt() and 0xff
        return (first and 0xfe) == 0xfc || (first == 0xfe && (second and 0xc0) == 0x80)
    }

    private fun ipv4Bytes(host: String): ByteArray? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val bytes = parts.map { it.toIntOrNull()?.takeIf { value -> value in 0..255 } ?: return null }
        return ByteArray(4) { bytes[it].toByte() }
    }

    /** Parses literals only; hostnames must never trigger a DNS lookup here. */
    private fun literalAddress(host: String): ByteArray? =
        if (':' in host) runCatching { InetAddress.getByName(host).address }.getOrNull() else null
}
