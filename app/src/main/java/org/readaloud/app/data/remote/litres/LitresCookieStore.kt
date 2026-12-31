// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.litres

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Cookie
import okhttp3.HttpUrl
import org.readaloud.app.data.local.prefs.SecretKey
import org.readaloud.app.data.local.prefs.SecretRead
import org.readaloud.app.data.local.prefs.SecureSecretStore

/**
 * The Litres session cookie store (LITRES_PROVIDER_DESIGN 7, plan LI1.3) -
 * the session side of the two-client architecture.
 *
 * - The **anonymous client** never consults this store: anonymity is
 *   structural, not a discipline (signed-in or not, search/reviews/trial/
 *   covers/anonymous-tier metadata carry no cookies).
 * - The **session client** loads cookies from here per request through
 *   [loadForRequest] (proper domain-suffix + path matching, expiry honoured)
 *   and stores responses' cookies via [saveFromResponse]. Persistence is a
 *   **versioned JSON document** in the Keystore-backed
 *   [SecureSecretStore] under [SecretKey.LITRES_COOKIES] - a single string
 *   blob like every other slot, with a schema that enumerates every scope
 *   field (name, value, domain, path, expiresAt, secure, hostOnly): a
 *   name/value-only document could not restore cookie scope or lifetime
 *   (plan review finding 4).
 *
 * Corruption/unsupported-version handling: the document is DISCARDED (the
 * session is gone; the Expired ladder re-authenticates) - never a crash,
 * never a half-restore. Sign-out is [clear] (LI4's auth manager calls it;
 * the WebView cookie wipe lives beside the dialog, not here).
 */
@Singleton
class LitresCookieStore @Inject constructor(
    private val secretStore: SecureSecretStore,
) {

    /** Versioned document schema; [version] guards forward compatibility. */
    @Serializable
    private data class StoredCookie(
        val name: String,
        val value: String,
        val domain: String,
        val path: String,
        val expiresAt: Long?,
        val secure: Boolean = false,
        @SerialName("hostOnly") val hostOnly: Boolean = false,
    )

    @Serializable
    private data class Document(
        val version: Int = VERSION,
        val cookies: List<StoredCookie> = emptyList(),
    )

    private val json = Json { ignoreUnknownKeys = true }

    private val cookies = mutableListOf<Cookie>()

    /** Loads the persisted document into memory (restore; LI4 calls it). */
    suspend fun restore() = withContext(Dispatchers.IO) {
        when (val read = secretStore.read(SecretKey.LITRES_COOKIES)) {
            SecretRead.Absent -> Unit // no session
            SecretRead.Corrupt -> clearPersisted()
            is SecretRead.Value -> {
                val doc = runCatching { json.decodeFromString(Document.serializer(), read.text) }.getOrNull()
                if (doc == null || doc.version != VERSION) {
                    clearPersisted()
                } else {
                    synchronized(cookies) {
                        cookies.clear()
                        cookies.addAll(doc.cookies.mapNotNull { it.toOkHttp() })
                    }
                }
            }
        }
    }

    /** Every stored cookie for [url] (domain-suffix + path matched, unexpired). */
    fun loadForRequest(url: HttpUrl): List<Cookie> = synchronized(cookies) {
        val now = System.currentTimeMillis()
        cookies.removeAll { it.expiresAt <= now }
        cookies.filter { it.matches(url) }
    }

    /** Persists the response's cookies (replacing same-name same-domain ones). */
    fun saveFromResponse(url: HttpUrl, received: List<Cookie>) = synchronized(cookies) {
        for (cookie in received) {
            cookies.removeAll {
                it.name == cookie.name && it.domain == cookie.domain && it.path == cookie.path
            }
            if (cookie.persistent) cookies.add(cookie)
        }
    }

    /** Persist the in-memory jar now (call after responses that set cookies). */
    suspend fun persist() = withContext(Dispatchers.IO) {
        val snapshot = synchronized(cookies) { cookies.toList() }
        val doc = Document(
            cookies = snapshot.map {
                StoredCookie(
                    name = it.name,
                    value = it.value,
                    domain = it.domain,
                    path = it.path,
                    expiresAt = it.expiresAt,
                    secure = it.secure,
                    hostOnly = it.hostOnly,
                )
            },
        )
        secretStore.save(SecretKey.LITRES_COOKIES, json.encodeToString(Document.serializer(), doc))
    }

    /** Sign-out: memory AND the persisted blob (the WebView wipe lives in LI4). */
    suspend fun clear() = withContext(Dispatchers.IO) {
        synchronized(cookies) { cookies.clear() }
        clearPersisted()
    }

    /**
     * The session credential for the `session-id` HEADER (LI0.4): the value
     * of the `SID` cookie the login set - the login response's `data.sid`
     * and the SID cookie carry the same value. Null when signed out.
     */
    fun sidValue(): String? = synchronized(cookies) {
        cookies.firstOrNull { it.name == "SID" }?.value
    }

    private suspend fun clearPersisted() {
        secretStore.delete(SecretKey.LITRES_COOKIES)
    }

    private fun StoredCookie.toOkHttp(): Cookie? {
        // okhttp rejects a leading dot on domain() - a leading dot means a
        // DOMAIN cookie, expressed as domain() + hostOnly=false.
        val host = domain.removePrefix(".")
        if (host.isBlank()) return null
        val builder = Cookie.Builder()
            .name(name)
            .value(value)
            .path(path.ifBlank { "/" })
        if (hostOnly) builder.hostOnlyDomain(host) else builder.domain(host)
        expiresAt?.let { if (it > 0) builder.expiresAt(it) }
        if (secure) builder.secure()
        return runCatching { builder.build() }.getOrNull()
    }

    companion object {
        const val VERSION = 1
    }
}
