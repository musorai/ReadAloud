// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.litres

import android.webkit.CookieManager
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The Litres sign-in state machine (LITRES_PROVIDER_DESIGN 9, plan LI4.1).
 *
 * There is NO password path: sign-in is the in-app WebView loading the
 * store's own login page (LI0.4: scripted logins are rejected by the
 * edge - a real browser engine is the only working flow, so the WebView is
 * not merely robust, it is required). On success the WebView's
 * `CookieManager` holds the session; the manager HARVESTS the litres.ru
 * cookies into [LitresCookieStore] (the app's Keystore-backed jar) and
 * wipes the WebView's litres.ru copies - at rest the session lives only in
 * the Keystore-backed store. Sign-out clears all three surfaces: the
 * secure blob, the in-memory jar, and the WebView's litres.ru cookies
 * (per-host expiry - never `removeAllCookies`, which would sign out other
 * providers).
 *
 * No BadCredentials state exists: the app never handles credentials.
 */
@Singleton
class LitresAuthManager @Inject constructor(
    private val cookieStore: LitresCookieStore,
    @org.readaloud.app.di.ApplicationScope private val appScope: CoroutineScope,
) {

    enum class State { SignedOut, Connecting, SignedIn, Expired }

    private val _state = MutableStateFlow(State.SignedOut)
    val state: StateFlow<State> = _state

    private var harvestJob: Job? = null

    /** Restores the persisted session (startup / bootstrap). */
    suspend fun restore() {
        cookieStore.restore()
        _state.value = if (cookieStore.sidValue() != null) State.SignedIn else State.SignedOut
    }

    /**
     * The WebView sign-in begins: the state moves to Connecting and the
     * harvest poller starts watching the WebView's CookieManager for the
     * session cookie the login sets (`SID` - the same value as the login
     * response's `data.sid`). Polling every 1.5 s for up to 5 minutes.
     */
    fun beginSignIn() {
        _state.value = State.Connecting
        harvestJob?.cancel()
        harvestJob = appScope.launch {
            val cm = CookieManager.getInstance()
            cm.setAcceptCookie(true)
            val deadline = System.currentTimeMillis() + POLL_BUDGET_MS
            while (System.currentTimeMillis() < deadline &&
                _state.value == State.Connecting
            ) {
                val sid = sidFromWebView(cm)
                if (sid != null) {
                    harvestWebViewCookies(cm)
                    cookieStore.persist()
                    _state.value = State.SignedIn
                    return@launch
                }
                delay(1_500)
            }
            if (_state.value == State.Connecting) _state.value = State.SignedOut
        }
    }

    /** The WebView was dismissed without completing the sign-in. */
    fun cancelSignIn() {
        if (_state.value == State.Connecting) _state.value = State.SignedOut
        harvestJob?.cancel()
    }

    /**
     * An entitled call answered the stale-session shape (401/403 on a
     * signed-in flow): the state flips to Expired - the ladder offers
     * re-login. Never raised for a plain unentitled book (design 3).
     */
    fun markExpired() {
        if (_state.value == State.SignedIn || _state.value == State.Connecting) {
            _state.value = State.Expired
        }
    }

    /** Sign-out: the secure blob, the in-memory jar, the WebView cookies. */
    fun signOut() {
        harvestJob?.cancel()
        appScope.launch { cookieStore.clear() }
        val cm = CookieManager.getInstance()
        // Per-host expiry: removeAllCookies would sign out other providers.
        for (host in listOf("https://litres.ru", "https://www.litres.ru",
                "https://api.litres.ru", "https://partnersdnld.litres.ru")) {
            for (name in listOf("SID", "domain_sid", "supersid", "auth_type",
                    "was_authorized", "__Secure-session_context")) {
                cm.setCookie(host, "$name=; Max-Age=0; Path=/")
            }
        }
        cm.flush()
        _state.value = State.SignedOut
    }

    /** Reads the SID cookie value from the WebView jar, if present. */
    private fun sidFromWebView(cm: CookieManager): String? =
        cm.getCookie("https://www.litres.ru/")
            ?.split(";")
            ?.map { it.trim() }
            ?.firstOrNull { it.startsWith("SID=") }
            ?.removePrefix("SID=")
            ?.takeIf { it.isNotBlank() }

    /**
     * Copies every litres.ru cookie from the WebView jar into the store
     * (shape: name=value; pairs per host). The WebView's own copies are
     * then expired per host - the Keystore-backed store is the only
     * at-rest copy (the review blocker's three-store rule).
     */
    private fun harvestWebViewCookies(cm: CookieManager) {
        for (host in listOf("https://litres.ru", "https://www.litres.ru",
                "https://api.litres.ru", "https://partnersdnld.litres.ru")) {
            val raw = cm.getCookie(host) ?: continue
            val received = raw.split(";").mapNotNull { pair ->
                val name = pair.substringBefore("=").trim()
                val value = pair.substringAfter("=", "").trim()
                if (name.isBlank() || value.isBlank()) return@mapNotNull null
                Cookie.Builder()
                    .name(name)
                    .value(value)
                    .domain(host.removePrefix("https://").removePrefix("www."))
                    .path("/")
                    .expiresAt(System.currentTimeMillis() + 30L * 24 * 60 * 60 * 1000)
                    .build()
            }
            val jarUrl = host.toHttpUrl()
            cookieStore.saveFromResponse(jarUrl, received)
            // Wipe the WebView's copy of this host's cookies (per-host set
            // -cookie with an expired value; never removeAllCookies).
            raw.split(";").forEach { pair ->
                val name = pair.substringBefore("=").trim()
                if (name.isNotBlank()) {
                    cm.setCookie(host, "$name=; Max-Age=0; Path=/")
                }
            }
        }
        cm.flush()
    }

    companion object {
        /** The harvest poll budget: 5 minutes, then Connecting -> SignedOut. */
        const val POLL_BUDGET_MS = 5L * 60 * 1000
    }
}
