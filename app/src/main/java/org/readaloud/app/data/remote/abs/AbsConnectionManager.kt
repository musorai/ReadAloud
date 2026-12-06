package org.readaloud.app.data.remote.abs

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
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
import org.readaloud.app.data.local.prefs.SecureSecretStore
import org.readaloud.app.domain.repository.SettingsRepository

/**
 * Owns the connection lifecycle: login, library/folder selection, disconnect,
 * and restoring a stored session on app start. UI (Settings, browse banner)
 * observes [state].
 */
@Singleton
class AbsConnectionManager @Inject constructor(
    private val client: AbsClient,
    private val settingsRepository: SettingsRepository,
    private val tokenHolder: AbsTokenHolder,
    private val hostHolder: AbsHostHolder,
    private val secretStore: SecureSecretStore,
    private val dataStore: DataStore<Preferences>,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow(AbsConnectionState())
    val state: StateFlow<AbsConnectionState> = _state.asStateFlow()

    init {
        scope.launch {
            val url = client.configuredUrl()
            val token = dataStore.data.first()[KEY_TOKEN]
            if (url.isNotBlank() && !token.isNullOrBlank()) {
                tokenHolder.set(token)
                hostHolder.set(url)
                _state.update { it.copy(status = AbsConnectionStatus.CONNECTED) }
                refreshLibraries()
            }
        }
    }

    suspend fun connect(url: String, username: String, password: String): Result<Unit> {
        _state.update { it.copy(status = AbsConnectionStatus.CONNECTING) }
        return runCatching {
            client.login(url, username, password)
            dataStore.edit { it[KEY_USER] = username }
            hostHolder.set(url)
            refreshLibraries()
            _state.update { it.copy(status = AbsConnectionStatus.CONNECTED) }
        }.onFailure { e ->
            _state.update {
                it.copy(
                    status = when (e) {
                        is AbsAuthException -> AbsConnectionStatus.UNAUTHORIZED
                        else -> AbsConnectionStatus.UNREACHABLE
                    },
                )
            }
        }
    }

    suspend fun refreshLibraries() {
        runCatching { client.libraries() }
            .onSuccess { response ->
                val libraries = response.libraries.filter { it.id.isNotBlank() }
                _state.update { it.copy(libraries = libraries) }
                ensureLibrarySelection(libraries)
            }
            .onFailure { e ->
                if (e !is AbsAuthException) {
                    _state.update { it.copy(status = AbsConnectionStatus.UNREACHABLE) }
                }
            }
    }

    private suspend fun ensureLibrarySelection(libraries: List<AbsLibrary>) {
        if (libraries.isEmpty()) return
        val settings = settingsRepository.settings.first()
        val library = libraries.firstOrNull { it.id == settings.absLibraryId } ?: libraries.first()
        val folderValid = library.folders.any { it.id == settings.absFolderId && settings.absFolderId.isNotBlank() }
        val folder = library.folders.firstOrNull { it.id == settings.absFolderId && folderValid }
            ?: library.folders.firstOrNull()
        if (library.id != settings.absLibraryId) settingsRepository.setAbsLibraryId(library.id)
        if (folder != null && folder.id != settings.absFolderId) settingsRepository.setAbsFolderId(folder.id)
    }

    suspend fun selectLibrary(libraryId: String) {
        settingsRepository.setAbsLibraryId(libraryId)
        val library = _state.value.libraries.firstOrNull { it.id == libraryId }
        library?.folders?.firstOrNull()?.let { settingsRepository.setAbsFolderId(it.id) }
    }

    suspend fun selectFolder(folderId: String) {
        settingsRepository.setAbsFolderId(folderId)
    }

    suspend fun disconnect() {
        tokenHolder.set(null)
        hostHolder.set(null)
        secretStore.deleteSecret()
        dataStore.edit { prefs ->
            prefs.remove(KEY_TOKEN)
            prefs.remove(KEY_USER)
        }
        settingsRepository.setAbsUrl("")
        settingsRepository.setAbsLibraryId("")
        settingsRepository.setAbsFolderId("")
        _state.update {
            AbsConnectionState(status = AbsConnectionStatus.DISCONNECTED, libraries = emptyList())
        }
    }

    private companion object {
        val KEY_TOKEN = stringPreferencesKey("abs_token")
        val KEY_USER = stringPreferencesKey("abs_user")
    }
}