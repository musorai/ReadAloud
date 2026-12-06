package org.readaloud.app.ui.screens.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.SourcePreference
import org.readaloud.app.domain.repository.SettingsRepository
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val connectionManager: org.readaloud.app.data.remote.abs.AbsConnectionManager,
) : ViewModel() {

    val settings: StateFlow<AppSettings> = settingsRepository.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppSettings())

    val connection: StateFlow<org.readaloud.app.data.remote.abs.AbsConnectionState> =
        connectionManager.state

    fun onConnect(url: String, username: String, password: String) {
        viewModelScope.launch { connectionManager.connect(url, username, password) }
    }

    fun onDisconnect() {
        viewModelScope.launch { connectionManager.disconnect() }
    }

    fun onLibrarySelected(id: String) {
        viewModelScope.launch { connectionManager.selectLibrary(id) }
    }

    fun onFolderSelected(id: String) {
        viewModelScope.launch { connectionManager.selectFolder(id) }
    }

    fun onWifiOnly(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setAbsWifiOnly(enabled) }
    }

    fun onDownloadDestination(destination: org.readaloud.app.domain.model.DownloadDestination) {
        viewModelScope.launch {
            settingsRepository.setDownloadDestination(destination)
            if (destination == org.readaloud.app.domain.model.DownloadDestination.ASK) {
                settingsRepository.setRememberDownloadDestination(false)
            }
        }
    }

    fun onPreferredSource(preference: SourcePreference) {
        viewModelScope.launch { settingsRepository.setPreferredSource(preference) }
    }

    /** Toggle a language in the preferred set; empty set means all languages. */
    fun onToggleLanguage(tag: String) {
        viewModelScope.launch {
            val current = settingsRepository.settings.first().preferredLanguages
            val updated = if (tag in current) current - tag else current + tag
            settingsRepository.setPreferredLanguages(updated)
        }
    }

    fun onClearLanguages() {
        viewModelScope.launch { settingsRepository.setPreferredLanguages(emptyList()) }
    }

    fun onNarrationPreference(preference: org.readaloud.app.domain.model.NarrationPreference) {
        viewModelScope.launch { settingsRepository.setNarrationPreference(preference) }
    }

    fun onPlaybackSpeed(speed: Float) {
        viewModelScope.launch { settingsRepository.setPlaybackSpeed(speed) }
    }

    fun onSkipInterval(seconds: Int) {
        viewModelScope.launch { settingsRepository.setSkipIntervalSeconds(seconds) }
    }

    fun onCacheLimit(gigabytes: Long) {
        viewModelScope.launch { settingsRepository.setCacheLimitBytes(gigabytes * 1_000_000_000L) }
    }

    fun onAutoCleanup(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setAutoCleanup(enabled) }
    }

    fun onEnrichment(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setEnrichmentEnabled(enabled) }
    }
}