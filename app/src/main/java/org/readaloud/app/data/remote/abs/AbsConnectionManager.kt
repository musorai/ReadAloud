package org.readaloud.app.data.remote.abs

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.readaloud.app.data.local.prefs.SecretKey
import org.readaloud.app.data.local.prefs.SecureSecretStore
import org.readaloud.app.data.local.prefs.dataWithIoFallback
import org.readaloud.app.domain.repository.SettingsRepository
import org.readaloud.app.util.catching
import retrofit2.HttpException

/**
 * Owns the connection lifecycle: login, library/folder selection, disconnect,
 * and restoring a stored session on app start. UI (Settings, browse banner)
 * observes [state].
 *
 * A connect attempt commits nothing until login AND the library fetch both
 * succeeded (M26), so a failed attempt never overwrites a working session.
 */
@Singleton
class AbsConnectionManager @Inject constructor(
    private val client: AbsClient,
    private val bootstrap: AbsSessionBootstrap,
    private val settingsRepository: SettingsRepository,
    private val tokenHolder: AbsTokenHolder,
    private val hostHolder: AbsHostHolder,
    private val secretStore: SecureSecretStore,
    private val dataStore: DataStore<Preferences>,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The attempt paused behind the "Connect without encryption?" dialog (D6). */
    private data class PendingAttempt(val url: String, val username: String, val password: String)

    private var pendingInsecure: PendingAttempt? = null

    private val _state = MutableStateFlow(AbsConnectionState())
    val state: StateFlow<AbsConnectionState> = _state.asStateFlow()

    init {
        scope.launch { restoreOnStart() }
    }

    private suspend fun restoreOnStart() {
        // Minor 7: a storage failure at startup degrades to no session; it
        // must never crash the process.
        val outcome = catching { bootstrap.awaitReady() }
            .getOrElse { AbsSessionRestore.NoSession }
        when (outcome) {
            AbsSessionRestore.Restored -> {
                _state.update { it.copy(status = AbsConnectionStatus.CONNECTED) }
                refreshLibraries()
            }
            AbsSessionRestore.Unauthenticated ->
                // Keystore loss (F3.9), or a configured URL without any
                // restorable token: the user signs in again, nothing else is
                // dropped (minor 8).
                _state.update { it.copy(status = AbsConnectionStatus.UNAUTHORIZED) }
            AbsSessionRestore.NoSession -> Unit
        }
    }

    /**
     * Connects with the given credentials. The NORMALIZED base is computed
     * once and used for login, the library fetch AND the commit (B1/B2), so
     * the stored URL always carries an explicit scheme and the confirmed http
     * fallback is what actually gets stored. URL, token, user and secret are
     * committed together only after login AND the library fetch succeeded
     * (M26); a failure leaves the previously stored configuration untouched.
     *
     * A TLS failure against a https URL ALWAYS surfaces as
     * [AbsConnectionStatus.NEEDS_INSECURE_CONFIRM] (re-check MAJOR-1: also on
     * the sign-in-again path, which used to swallow it behind a stale
     * UNAUTHORIZED); after the user confirms, retry with allowInsecure = true,
     * which reconnects over plain http (D6).
     *
     * Only a CONNECTED status counts as a live session worth preserving on a
     * failure (re-check MAJOR-1): a token in the holder alone is NOT one —
     * after a 401 refresh the holder still carries the REJECTED token while
     * the status is UNAUTHORIZED, and treating it as a session kept every
     * sign-in-again failure invisible. A failed attempt also sets
     * [AbsConnectionState.lastConnectFailure] so the form can show why.
     */
    suspend fun connect(
        url: String,
        username: String,
        password: String,
        allowInsecure: Boolean = false,
    ): Result<Unit> {
        // MINOR-3: the one-time restore must have run before any connect, so a
        // cold-process sign-in-again sees the migrated URL and stored state.
        bootstrap.awaitReady()
        val liveSession = _state.value.status == AbsConnectionStatus.CONNECTED
        if (!liveSession) {
            _state.update { it.copy(status = AbsConnectionStatus.CONNECTING, lastConnectFailure = null) }
        } else {
            _state.update { it.copy(lastConnectFailure = null) }
        }
        return catching {
            val base = if (allowInsecure) AbsUrls.withHttpScheme(url) else AbsUrls.normalize(url)
            val token = client.authenticate(base, username, password)
            // Validate the NEW credentials against the server BEFORE any commit:
            // the holders carry them only for the duration of the check, and a
            // commit failure rolls them back with everything else (minor 4).
            val libraries = withTemporaryCredentials(base, token) {
                val fetched = client.fetchLibraries(base).libraries.filter { it.id.isNotBlank() }
                client.commitSession(base, username, token, password)
                fetched
            }
            pendingInsecure = null
            _state.update {
                it.copy(
                    libraries = libraries,
                    status = AbsConnectionStatus.CONNECTED,
                    lastConnectFailure = null,
                )
            }
            ensureLibrarySelection(libraries)
        }.fold(
            onSuccess = { Result.success(Unit) },
            onFailure = { t ->
                // Minor 2: the plaintext credentials are kept ONLY while the
                // app waits for the insecure-connection confirmation.
                pendingInsecure = null
                val nextStatus = when {
                    // D6, re-check MAJOR-1: the insecure fallback is offered
                    // for EVERY TLS failure, live session or not.
                    !allowInsecure && isTlsFailure(t) -> {
                        pendingInsecure = PendingAttempt(url, username, password)
                        AbsConnectionStatus.NEEDS_INSECURE_CONFIRM
                    }
                    liveSession -> _state.value.status
                    t is AbsAuthException -> AbsConnectionStatus.UNAUTHORIZED
                    else -> AbsConnectionStatus.UNREACHABLE
                }
                val failure = when {
                    // The D6 dialog is the surface for a TLS failure; no extra text.
                    !allowInsecure && isTlsFailure(t) -> null
                    t is AbsAuthException -> AbsConnectFailure.BAD_CREDENTIALS
                    else -> AbsConnectFailure.UNREACHABLE
                }
                _state.update {
                    it.copy(
                        status = nextStatus,
                        lastConnectFailure = if (nextStatus == AbsConnectionStatus.NEEDS_INSECURE_CONFIRM) null else failure,
                    )
                }
                Result.failure(t)
            },
        )
    }

    /** Confirmed "Connect without encryption?" (D6): retry the pending attempt over http. */
    suspend fun connectInsecure(): Result<Unit> {
        val attempt = pendingInsecure
        if (_state.value.status != AbsConnectionStatus.NEEDS_INSECURE_CONFIRM || attempt == null) {
            return Result.failure(IllegalStateException("No pending connection attempt"))
        }
        return connect(attempt.url, attempt.username, attempt.password, allowInsecure = true)
    }

    /** Cancelled the confirmation dialog: back to the plain disconnected state. */
    fun cancelInsecureConfirm() {
        pendingInsecure = null
        _state.update { it.copy(status = AbsConnectionStatus.DISCONNECTED) }
    }

    /**
     * M25: a rejected session is a real status, shown by Settings with the
     * "Sign in again" form — not a silent failure. A success (re)sets
     * CONNECTED so a transient UNREACHABLE never sticks (minor 8).
     *
     * Re-check MINOR-1: the session generation is snapshotted at the start and
     * the result is DROPPED when it changed mid-flight, so a disconnect racing
     * the refresh neither resurrects CONNECTED/UNAUTHORIZED after the
     * DISCONNECTED state, nor writes library/folder ids back behind
     * [disconnect]'s clearAbsConnection.
     */
    suspend fun refreshLibraries() {
        val generation = client.sessionGenerationValue()
        catching { client.libraries() }
            .onSuccess { response ->
                if (client.sessionGenerationValue() != generation) return
                val libraries = response.libraries.filter { it.id.isNotBlank() }
                _state.update {
                    it.copy(libraries = libraries, status = AbsConnectionStatus.CONNECTED)
                }
                ensureLibrarySelection(libraries)
            }
            .onFailure { e ->
                if (client.sessionGenerationValue() != generation) return
                _state.update {
                    it.copy(
                        status = when {
                            e is AbsAuthException -> AbsConnectionStatus.UNAUTHORIZED
                            e is HttpException && (e.code() == 401 || e.code() == 403) ->
                                AbsConnectionStatus.UNAUTHORIZED
                            else -> AbsConnectionStatus.UNREACHABLE
                        },
                    )
                }
            }
    }

    /**
     * F3.4 (H8): the stored library selection wins; the FIRST library is a
     * fallback for a fresh connect, and it is persisted immediately, so every
     * consumer (browse, search, uploads) uses the same library. Library and
     * folder are written in ONE edit (F3.10, M29).
     */
    private suspend fun ensureLibrarySelection(libraries: List<AbsLibrary>) {
        if (libraries.isEmpty()) return
        val settings = settingsRepository.settings.first()
        val library = libraries.firstOrNull { it.id == settings.absLibraryId } ?: libraries.first()
        val folder = library.folders.firstOrNull { it.id == settings.absFolderId }
            ?: library.folders.firstOrNull()
        if (library.id != settings.absLibraryId || (folder != null && folder.id != settings.absFolderId)) {
            settingsRepository.setAbsLibrarySelection(library.id, folder?.id.orEmpty())
        }
    }

    suspend fun selectLibrary(libraryId: String) {
        val folder = _state.value.libraries.firstOrNull { it.id == libraryId }
            ?.folders?.firstOrNull()?.id.orEmpty()
        settingsRepository.setAbsLibrarySelection(libraryId, folder)
    }

    suspend fun selectFolder(folderId: String) {
        settingsRepository.setAbsFolderId(folderId)
    }

    suspend fun disconnect() {
        pendingInsecure = null
        // M28: bump the generation so a concurrent re-login aborts instead of
        // resurrecting the session the user just disconnected.
        client.invalidateSession()
        hostHolder.set(null)
        secretStore.delete(SecretKey.TOKEN)
        secretStore.delete(SecretKey.PASSWORD)
        dataStore.edit { prefs ->
            prefs.remove(AbsPrefs.LEGACY_TOKEN)
            prefs.remove(AbsPrefs.USER)
        }
        // One edit for the settings-owned keys (F3.10, M29); the remembered
        // download destination goes with them (F3.9, DESIGN "Disconnect clears
        // absUrl/absToken/absLibraryId/absFolderId and the remembered destination").
        settingsRepository.clearAbsConnection()
        _state.update {
            AbsConnectionState(status = AbsConnectionStatus.DISCONNECTED, libraries = emptyList())
        }
    }

    /**
     * Publishes temporary credentials to the holders for a single validation
     * call, restoring the previous values on failure so a rejected attempt
     * leaves the current session intact (M26).
     *
     * Re-check MINOR-2: the restore is skipped when the session generation
     * changed meanwhile (the user disconnected while the validation was in
     * flight) — the old token must never be restored over a cleared session.
     */
    private suspend fun <T> withTemporaryCredentials(base: String, token: String, block: suspend () -> T): T {
        val generation = client.sessionGenerationValue()
        val previousToken = tokenHolder.token.value
        val previousHost = hostHolder.host.value
        tokenHolder.set(token)
        hostHolder.set(base)
        return try {
            block()
        } catch (t: Throwable) {
            if (client.sessionGenerationValue() == generation) {
                tokenHolder.set(previousToken)
                hostHolder.setNormalized(previousHost)
            }
            throw t
        }
    }

    internal companion object {
        /**
         * TLS failure detection for the D6 fallback (F3.3): walks the cause
         * chain for an SSL failure. Unit-tested directly; MockWebServer cannot
         * produce a real TLS rejection over plain http.
         */
        internal fun isTlsFailure(t: Throwable): Boolean {
            var cause: Throwable? = t
            while (cause != null) {
                if (cause is javax.net.ssl.SSLException) return true
                cause = cause.cause
            }
            return false
        }
    }
}
