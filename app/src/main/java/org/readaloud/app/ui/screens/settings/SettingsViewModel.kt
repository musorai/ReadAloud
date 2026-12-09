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
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoveryScope
import org.readaloud.app.domain.model.SourcePreference
import org.readaloud.app.domain.repository.SettingsRepository
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val connectionManager: org.readaloud.app.data.remote.abs.AbsConnectionManager,
    private val digestScheduler: org.readaloud.app.data.notifications.UpdateDigestScheduler,
    private val yandexAuthManager: org.readaloud.app.data.remote.yandex.YandexAuthManager,
) : ViewModel() {

    /** Yandex Books session (plan Y2.5): restored at init, exposed to the account row. */
    val yandexState: kotlinx.coroutines.flow.StateFlow<org.readaloud.app.data.remote.yandex.YandexAuthManager.State> =
        yandexAuthManager.state

    init {
        viewModelScope.launch { yandexAuthManager.restore() }
    }

    fun yandexAuthorizeUrl(): String = yandexAuthManager.buildAuthorizeUrl()

    fun onYandexRedirect(url: String, onConsumed: () -> Unit) {
        viewModelScope.launch {
            if (yandexAuthManager.handleRedirect(url)) onConsumed()
        }
    }

    fun onYandexSignOut() {
        viewModelScope.launch { yandexAuthManager.signOut() }
    }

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

    /**
     * Source management (unified catalogue design 4.1): discovery enablement
     * per source. An empty stored list means "all enabled"; toggling writes
     * an explicit list and collapses back to empty when everything eligible
     * is on. Discovery enablement is independent of the ABS connection state.
     */
    fun onSourceToggled(source: BookSource, enabled: Boolean) {
        viewModelScope.launch {
            val settings = settingsRepository.settings.first()
            val current = DiscoveryScope.enabledSources(settings).map { it.name }.toMutableList()
            if (enabled) {
                if (source.name !in current) current.add(source.name)
            } else {
                current.remove(source.name)
            }
            // Collapse to the empty "all enabled" default ONLY when the new
            // list is exactly the default set and holds no opt-in source;
            // otherwise persist the explicit list (review finding 5: an
            // opt-in source in the list must survive the collapse check).
            val next = if (current.toSet() == DiscoveryScope.defaultEnabledNames(settings) &&
                current.none { it in DiscoveryScope.optInNames }
            ) {
                emptyList()
            } else {
                current
            }
            settingsRepository.setEnabledSources(next)
        }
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

    /** Show/hide a Home shelf; hiding removes the lane, never the data. */
    fun onToggleShelfVisible(type: org.readaloud.app.domain.model.ShelfType, visible: Boolean) {
        viewModelScope.launch {
            val hidden = settingsRepository.settings.first().hiddenShelves.toMutableList()
            if (visible) hidden.remove(type.name) else if (type.name !in hidden) hidden.add(type.name)
            settingsRepository.setShelfHidden(hidden)
        }
    }

    /** Move a shelf up/down in the Home order (stable, explicit). */
    fun onMoveShelf(type: org.readaloud.app.domain.model.ShelfType, up: Boolean) {
        viewModelScope.launch {
            val current = settingsRepository.settings.first().shelfOrder
                .ifEmpty {
                    org.readaloud.app.domain.model.DEFAULT_SHELF_ORDER.map { it.name }
                }
                .toMutableList()
            val index = current.indexOf(type.name)
            if (index < 0) return@launch
            val target = if (up) index - 1 else index + 1
            if (target !in current.indices) return@launch
            current.removeAt(index)
            current.add(target, type.name)
            settingsRepository.setShelfOrder(current)
        }
    }

    fun onRestoreShelfDefaults() {
        viewModelScope.launch {
            settingsRepository.setShelfHidden(emptyList())
            settingsRepository.setShelfOrder(emptyList())
        }
    }

    // --- Update notifications (plan Task 15.3) ---

    fun onUpdateNotifications(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setUpdateNotificationsEnabled(enabled)
            digestScheduler.reschedule()
        }
    }

    fun onToggleMutedUpdateType(type: org.readaloud.app.domain.model.FollowEntityType) {
        viewModelScope.launch {
            val muted = settingsRepository.settings.first().mutedUpdateTypes.toMutableList()
            if (type.name in muted) muted.remove(type.name) else muted.add(type.name)
            settingsRepository.setMutedUpdateTypes(muted)
        }
    }

    fun onUpdateDigest(digest: org.readaloud.app.domain.model.UpdateDigest) {
        viewModelScope.launch {
            settingsRepository.setUpdateDigest(digest)
            digestScheduler.reschedule()
        }
    }
}