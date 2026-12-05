package org.readaloud.app.ui.screens.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.SourcePreference
import org.readaloud.app.domain.repository.SettingsRepository
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
) : ViewModel() {

    val settings: StateFlow<AppSettings> = settingsRepository.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppSettings())

    fun onPreferredSource(preference: SourcePreference) {
        viewModelScope.launch { settingsRepository.setPreferredSource(preference) }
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
}