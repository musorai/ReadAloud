// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.yandex

import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.readaloud.app.data.local.prefs.SecretKey
import org.readaloud.app.data.local.prefs.SecureSecretStore

/**
 * The Yandex Books session (plan Y2.2, design 1.5): the user signs in through
 * the REAL Yandex OAuth page in an in-app WebView (ABS precedent - the user
 * only ever enters credentials into the actual service); this manager
 * captures the resulting implicit-flow token from the redirect URL and stores
 * it via [SecureSecretStore] under its own namespaced key (plan R4:
 * `SecureSecretStore.SecretKeys.YANDEX_BOOKS_TOKEN` - never the ABS slot).
 *
 * **Auth-Token assumption (plan Y2 fork):** the token is sent as an
 * `Auth-Token` header on allow-listed API authorities only (the HTTP client
 * strips it on any cross-host redirect). Y0.3 verifies this unlocks entitled
 * playlist audio; if the live check selects the cookie branch instead, the
 * transport layer swaps the header for a scoped cookie jar and sign-out
 * additionally clears WebView cookies - state and storage here are unchanged
 * (pre-designed fork, plan R9).
 *
 * The redirect is validated against an allow-list predicate AND the
 * anti-CSRF `state` (the OSS-client flow). The default predicate accepts
 * redirects whose fragment carries `access_token` on Yandex hosts or the
 * Bookmate deep-link scheme; **Y0.3 pins the exact redirect target** and
 * tightens this list.
 *
 * State machine: SignedOut -> (redirect captured) -> SignedIn -> (401
 * observed by the ladder) -> Expired -> (re-auth) -> SignedIn. Session state
 * is runtime-only; the token is re-read from the store on restore (silent
 * sign-in).
 */
@Singleton
class YandexAuthManager @Inject constructor(
    private val secretStore: SecureSecretStore,
) {

    enum class State { SignedOut, SignedIn, Expired }

    private val _state = MutableStateFlow(State.SignedOut)
    val state: StateFlow<State> = _state.asStateFlow()

    private val random = SecureRandom()

    /** The anti-CSRF state of the sign-in flow currently in flight, if any. */
    private var flowState: String? = null

    /** Restore the persisted token at startup (silent sign-in). */
    suspend fun restore() {
        val token = readToken()
        _state.value = if (token.isNullOrBlank()) State.SignedOut else State.SignedIn
    }

    /** The credential header value for allow-listed API calls, or null signed out. */
    suspend fun credentialHeader(): String? {
        if (_state.value == State.SignedOut) return null
        return readToken()?.takeIf { it.isNotBlank() }
    }

    /**
     * The token via the keyed store; a CORRUPT read (Keystore key lost, e.g.
     * after a backup restore) signs the session out - the caller turns that
     * into the re-login row, never a silent half-session (the store's S3
     * contract).
     */
    private suspend fun readToken(): String? =
        when (val read = secretStore.read(SecretKey.YANDEX_BOOKS_TOKEN)) {
            is org.readaloud.app.data.local.prefs.SecretRead.Value -> read.text
            else -> null
        }

    /** The OAuth authorize page URL for the in-app WebView. */
    fun buildAuthorizeUrl(): String {
        val bytes = ByteArray(16).also { random.nextBytes(it) }
        val state = bytes.joinToString("") { "%02x".format(it) }
        flowState = state
        return "https://oauth.yandex.ru/authorize" +
            "?response_type=token&client_id=$OAUTH_CLIENT_ID&state=$state"
    }

    /**
     * Consumes a redirect URL from the WebView. Returns true when the URL
     * matched the allow-list and the in-flight state, and carried an access
     * token - the caller closes the WebView. Unmatched URLs return false and
     * the WebView continues (the OAuth flow navigates several Yandex URLs
     * before completing).
     */
    suspend fun handleRedirect(url: String): Boolean {
        val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return false
        if (!redirectAllowed(uri)) return false
        val expected = flowState ?: return false
        val stateParam = queryParam(uri.rawQuery, "state")
            ?: queryParam(uri.rawFragment, "state")
        if (expected != stateParam) return false
        val token = queryParam(uri.rawQuery, "access_token")
            ?: queryParam(uri.rawFragment, "access_token")
            ?: return false
        flowState = null
        secretStore.save(SecretKey.YANDEX_BOOKS_TOKEN, token)
        _state.value = State.SignedIn
        return true
    }

    /** The ladder's 401 observation: the session expired; re-login required. */
    fun markExpired() {
        if (_state.value == State.SignedIn) _state.value = State.Expired
    }

    suspend fun signOut() {
        secretStore.delete(SecretKey.YANDEX_BOOKS_TOKEN)
        flowState = null
        _state.value = State.SignedOut
    }

    /**
     * The redirect allow-list (design 1.5): Yandex hosts and the Bookmate
     * deep-link schemes. The OAuth flow navigates several Yandex URLs before
     * completing; only a URL whose fragment/query carries the access token
     * completes a flow ([handleRedirect]). Y0.3 pins the exact redirect
     * target and tightens this predicate.
     */
    private fun redirectAllowed(uri: java.net.URI): Boolean {
        val scheme = uri.scheme?.lowercase() ?: return false
        return scheme == "bookmate" ||
            scheme == "yandexbooks" ||
            (scheme == "https" &&
                (uri.host?.endsWith("yandex.ru") == true || uri.host?.endsWith("yandex.net") == true))
    }

    /** First value for [name] in an `a=b&c=d` query/fragment string. */
    private fun queryParam(raw: String?, name: String): String? {
        raw ?: return null
        for (part in raw.split('&')) {
            if (part.substringBefore('=') == name) {
                return part.substringAfter('=').takeIf { it.isNotBlank() }
            }
        }
        return null
    }

    private companion object {
        /**
         * Bookmate's OAuth client (Yandex investigation 1.5; the same client
         * every OSS client uses). No client secret: implicit flow.
         */
        const val OAUTH_CLIENT_ID = "4483e97bab6e486a9822973109a14d05"
    }
}
