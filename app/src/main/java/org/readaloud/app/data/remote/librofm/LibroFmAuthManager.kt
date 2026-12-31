// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.librofm

import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.readaloud.app.data.local.prefs.SecretKey
import org.readaloud.app.data.local.prefs.SecretRead
import org.readaloud.app.data.local.prefs.SecureSecretStore

/**
 * The libro.fm session (LIBROFM provider design 9, plan L2.1): the user
 * signs in with an in-app email+password form (the ABS-form precedent - NO
 * WebView; the login is a single JSON password grant to libro.fm's own
 * `POST /oauth/token`, the same call the official OkHttp-based app makes).
 * The password travels exactly once over TLS and is **never persisted** -
 * only the access token is, via [SecureSecretStore] under its namespaced
 * [SecretKey.LIBRO_FM_TOKEN] slot (never the ABS/Yandex slots).
 *
 * **L0.4-verified contract:** the grant returns `{access_token, created_at,
 * token_type}` - no refresh_token, no expires_in - and a stale bearer
 * answers the plain 401 shape. The state machine therefore has no refresh
 * branch:
 * - login failure HTTP **400** with body `{"status_code":401}` (verified
 *   live) maps to [State.BadCredentials] - the form shows "wrong email or
 *   password", never "session expired";
 * - network/5xx during sign-in stays [State.SignedOut] with a generic
 *   failure outcome;
 * - a 401 observed LATER by the ladder flips [State.SignedIn] ->
 *   [State.Expired] via [markExpired] (re-login required).
 *
 * The token is the credential header value for allow-listed API calls
 * ([bearerToken]); the HTTP client scopes its attachment to libro.fm API
 * paths and strips it across redirects (the ABS/Yandex credential-scoping
 * rule).
 */
@Singleton
class LibroFmAuthManager @Inject constructor(
    private val secretStore: SecureSecretStore,
    private val httpClient: LibroFmHttpClient,
    private val json: Json,
) {
    internal constructor(
        baseUrl: String,
        secretStore: SecureSecretStore,
        httpClient: LibroFmHttpClient,
        json: Json,
    ) : this(secretStore, httpClient, json) {
        this.baseUrl = baseUrl
    }

    private var baseUrl: String = "https://libro.fm"

    enum class State { SignedOut, Connecting, BadCredentials, SignedIn, Expired }

    /** The sign-in outcome for the form (the state alone cannot distinguish
     *  "bad credentials" from "network down" while staying SignedOut). */
    enum class LoginOutcome { SUCCESS, BAD_CREDENTIALS, FAILED }

    private val _state = MutableStateFlow(State.SignedOut)
    val state: StateFlow<State> = _state.asStateFlow()

    /**
     * Password-grant sign-in. On [LoginOutcome.SUCCESS] the token is
     * persisted under the librofm slot and the state is [State.SignedIn].
     * The password is used for this one TLS-protected call and never stored.
     */
    suspend fun login(email: String, password: String): LoginOutcome {
        if (email.isBlank() || password.isBlank()) return LoginOutcome.FAILED
        _state.value = State.Connecting
        val body = try {
            val grant = kotlinx.serialization.json.buildJsonObject {
                put("grant_type", kotlinx.serialization.json.JsonPrimitive("password"))
                put("username", kotlinx.serialization.json.JsonPrimitive(email))
                put("password", kotlinx.serialization.json.JsonPrimitive(password))
            }.toString()
            httpClient.postJson("$baseUrl/oauth/token", grant)
        } catch (e: LibroFmHttpClient.LibroFmForbiddenException) {
            _state.value = State.SignedOut
            return LoginOutcome.FAILED
        } catch (e: LibroFmHttpClient.LibroFmException) {
            // The verified bad-credentials shape is HTTP 400 with a 401 body:
            // the client raises LibroFmUnavailableException("HTTP 400 ...").
            if (e is LibroFmHttpClient.LibroFmUnavailableException &&
                e.message?.contains("HTTP 400") == true
            ) {
                _state.value = State.BadCredentials
                return LoginOutcome.BAD_CREDENTIALS
            }
            _state.value = State.SignedOut
            return LoginOutcome.FAILED
        }
        val token = runCatching {
            json.parseToJsonElement(body).jsonObject["access_token"]?.jsonPrimitive?.content
        }.getOrNull()
        if (token.isNullOrBlank()) {
            _state.value = State.SignedOut
            return LoginOutcome.FAILED
        }
        secretStore.save(SecretKey.LIBRO_FM_TOKEN, token)
        _state.value = State.SignedIn
        return LoginOutcome.SUCCESS
    }

    /**
     * Silent sign-in from the store (the app start via
     * [LibroFmSessionBootstrap]; also safe to call directly). A CORRUPT read
     * (Keystore key lost) deletes the blob and signs out - never a silent
     * half-session (the store's S3 contract).
     */
    suspend fun restore() {
        when (val read = secretStore.read(SecretKey.LIBRO_FM_TOKEN)) {
            is SecretRead.Value -> if (read.text.isNotBlank()) {
                _state.value = State.SignedIn
            } else {
                _state.value = State.SignedOut
            }
            is SecretRead.Corrupt -> {
                secretStore.delete(SecretKey.LIBRO_FM_TOKEN)
                _state.value = State.SignedOut
            }
            SecretRead.Absent -> _state.value = State.SignedOut
        }
    }

    /** The ladder's 401 observation: SignedIn -> Expired (re-login row). */
    fun markExpired() {
        if (_state.value == State.SignedIn) _state.value = State.Expired
    }

    /** The bearer token for allow-listed API calls, or null signed out. */
    suspend fun bearerToken(): String? {
        if (_state.value == State.SignedOut) return null
        return when (val read = secretStore.read(SecretKey.LIBRO_FM_TOKEN)) {
            is SecretRead.Value -> read.text.takeIf { it.isNotBlank() }
            is SecretRead.Corrupt -> {
                secretStore.delete(SecretKey.LIBRO_FM_TOKEN)
                _state.value = State.SignedOut
                null
            }
            SecretRead.Absent -> null
        }
    }

    /** Sign-out: the token is deleted exactly its own slot; state SignedOut. */
    suspend fun signOut() {
        secretStore.delete(SecretKey.LIBRO_FM_TOKEN)
        _state.value = State.SignedOut
    }
}
