// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.portability

import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class WebDavConflictException : IOException("The remote snapshot changed")

internal data class RemoteSnapshot(val encrypted: ByteArray?, val etag: String?)

class PrivateWebDav @Inject constructor(base: OkHttpClient) {
    private val client = base.newBuilder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).callTimeout(45, TimeUnit.SECONDS).build()

    internal fun target(input: String): HttpUrl {
        val url = requireNotNull(input.trim().toHttpUrlOrNull())
        require(url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null)
        require(url.isHttps || isPrivateAddress(url.host))
        require(url.pathSegments.last().isNotBlank()) { "Enter the URL of a single WebDAV file" }
        return url
    }

    internal suspend fun read(url: HttpUrl, username: String, password: String): RemoteSnapshot {
        // Apache labels a freshly written resource weak until its timestamp
        // settles. Retry the read briefly and never use a weak validator for PUT.
        repeat(3) { attempt ->
            val result = request(url, username, password).get().build().perform { response ->
                when (response.code) {
                    404 -> RemoteSnapshot(null, null)
                    200 -> {
                        val tag = response.headers("ETag").singleOrNull()
                        when {
                            tag != null && STRONG_ETAG.matches(tag) -> RemoteSnapshot(
                                checkNotNull(response.body).byteStream().use(DiscoveryBackup::read), tag,
                            )
                            tag != null && tag.startsWith("W/") && STRONG_ETAG.matches(tag.removePrefix("W/")) -> null
                            else -> throw IOException("A strong ETag is required")
                        }
                    }
                    else -> throw IOException("WebDAV read failed (${response.code})")
                }
            }
            if (result != null) return result
            if (attempt < 2) delay(1_100)
        }
        throw IOException("The server did not provide a strong ETag")
    }

    internal suspend fun write(url: HttpUrl, username: String, password: String, encrypted: ByteArray, previous: String?) {
        val request = request(url, username, password)
            .header(if (previous == null) "If-None-Match" else "If-Match", previous ?: "*")
            .put(encrypted.toRequestBody("application/octet-stream".toMediaType())).build()
        request.perform { response ->
            when (response.code) {
                200, 201, 204 -> Unit
                409, 412 -> throw WebDavConflictException()
                else -> throw IOException("WebDAV write failed (${response.code})")
            }
        }
    }

    private fun request(url: HttpUrl, username: String, password: String): Request.Builder {
        require(username.isBlank() == password.isBlank())
        require(username.isBlank() || url.isHttps)
        return Request.Builder().url(url).apply {
            if (username.isNotBlank()) header("Authorization", Credentials.basic(username, password, Charsets.UTF_8))
        }
    }

    private suspend fun <T> Request.perform(consume: (Response) -> T): T = suspendCancellableCoroutine { pending ->
        val active = client.newCall(this)
        pending.invokeOnCancellation { active.cancel() }
        active.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { pending.resumeWithException(e) }
            override fun onResponse(call: Call, response: Response) {
                response.use {
                    try {
                        pending.resume(consume(it))
                    } catch (error: Exception) {
                        pending.resumeWithException(error)
                    }
                }
            }
        })
    }

    private fun isPrivateAddress(host: String): Boolean {
        if (host == "localhost" || host == "::1") return true
        val segments = host.split('.')
        if (segments.size != 4) return false
        val address = segments.map { it.toIntOrNull()?.takeIf { part -> part in 0..255 } ?: return false }
        return address[0] == 127 || address[0] == 10 ||
            address[0] == 192 && address[1] == 168 || address[0] == 172 && address[1] in 16..31
    }

    private companion object {
        val STRONG_ETAG = Regex("\"[\\x21\\x23-\\x7e]+\"")
    }
}
