// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoveryFavourite
import org.readaloud.app.domain.model.SourcePreference
import org.readaloud.app.domain.repository.SettingsRepository
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val connectionManager: org.readaloud.app.data.remote.abs.AbsConnectionManager,
    private val digestScheduler: org.readaloud.app.data.notifications.UpdateDigestScheduler,
    private val yandexAuthManager: org.readaloud.app.data.remote.yandex.YandexAuthManager,
    private val libroFmAuthManager: org.readaloud.app.data.remote.librofm.LibroFmAuthManager,
    private val litresAuthManager: org.readaloud.app.data.remote.litres.LitresAuthManager,
) : ViewModel() {

    /** Yandex Books session (plan Y2.5): restored at init, exposed to the account row. */
    val yandexState: kotlinx.coroutines.flow.StateFlow<org.readaloud.app.data.remote.yandex.YandexAuthManager.State> =
        yandexAuthManager.state

    /** libro.fm session (LIBROFM provider design 9, plan L2.3): restored at
     *  app start by [org.readaloud.app.data.remote.librofm.LibroFmSessionBootstrap];
     *  the flow mirrors the manager's state machine for the account accordion. */
    val libroFmState: kotlinx.coroutines.flow.StateFlow<org.readaloud.app.data.remote.librofm.LibroFmAuthManager.State> =
        libroFmAuthManager.state

    /** Litres session (LITRES_PROVIDER_DESIGN 9, plan LI4.3): restored at
     *  app start by the LitresSessionBootstrap; the flow mirrors the state
     *  machine for the account accordion. */
    val litresState: kotlinx.coroutines.flow.StateFlow<org.readaloud.app.data.remote.litres.LitresAuthManager.State> =
        litresAuthManager.state

    /** The last sign-in outcome (the error row's input); null once consumed. */
    private val _libroFmLoginOutcome =
        MutableStateFlow<org.readaloud.app.data.remote.librofm.LibroFmAuthManager.LoginOutcome?>(null)
    val libroFmLoginOutcome:
        kotlinx.coroutines.flow.StateFlow<org.readaloud.app.data.remote.librofm.LibroFmAuthManager.LoginOutcome?> =
        _libroFmLoginOutcome.asStateFlow()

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

    /** libro.fm sign-in (LIBROFM provider design 9, plan L2.3): the email+
     *  password form calls this; the outcome drives the form's error row.
     *  The password is used once and never persisted (only the token is). */
    fun onLibroFmLogin(email: String, password: String) {
        viewModelScope.launch {
            _libroFmLoginOutcome.value = libroFmAuthManager.login(email, password)
        }
    }

    /** Consumes the sign-in outcome (the form clears its error row). */
    fun onLibroFmLoginOutcomeConsumed() {
        _libroFmLoginOutcome.value = null
    }

    /** The Litres sign-in opens the in-app WebView (the auth page); the
     *  manager harvests the session cookies on completion (LI4.1). */
    fun onLitresSignIn() = litresAuthManager.beginSignIn()

    /** The WebView dialog dismissed without completing the sign-in. */
    fun onLitresSignInCancelled() = litresAuthManager.cancelSignIn()

    fun onLitresSignOut() {
        viewModelScope.launch { litresAuthManager.signOut() }
    }

    fun onLibroFmSignOut() {
        viewModelScope.launch { libroFmAuthManager.signOut() }
    }

    fun moveSourcePriority(
        category: org.readaloud.app.domain.model.ListeningCategory,
        source: org.readaloud.app.domain.model.BookSource?,
        by: Int,
    ) {
        viewModelScope.launch { settingsRepository.moveSourcePriority(category, source, by) }
    }

    val settings: StateFlow<AppSettings> = settingsRepository.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppSettings())

    // --- Discovery section (discovery design "Settings and migration") ---

    fun toggleSearchProvider(provider: org.readaloud.app.domain.model.ExternalProviderId, enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setSearchProvider(provider, enabled) }
    }

    fun onSearchExternal(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setSearchExternalServices(enabled) }
    }

    fun onIncludeExternalInRecommendations(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setIncludeExternalInRecommendations(enabled) }
    }

    fun onStorefront(storefront: String) {
        viewModelScope.launch { settingsRepository.setDiscoveryStorefront(storefront) }
    }

    fun onSaveInterests(ids: List<String>, favourites: List<DiscoveryFavourite>) {
        viewModelScope.launch {
            settingsRepository.saveDiscoveryInterests(ids, favourites)
        }
    }

    val connection: StateFlow<org.readaloud.app.data.remote.abs.AbsConnectionState> =
        connectionManager.state

    fun onConnect(url: String, username: String, password: String) {
        viewModelScope.launch { connectionManager.connect(url, username, password) }
    }

    /** Confirmed the "Connect without encryption?" dialog (plan F3.3, D6). */
    fun onConnectInsecure() {
        viewModelScope.launch { connectionManager.connectInsecure() }
    }

    fun onCancelInsecureConnect() {
        connectionManager.cancelInsecureConfirm()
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
     * per source. The read-modify-write (and the collapse-to-default rule)
     * lives in the repository, inside ONE edit, so quick toggles cannot lose
     * each other's updates (M29). Discovery enablement is independent of the
     * ABS connection state.
     */
    fun onSourceToggled(source: BookSource, enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setSourceEnabled(source.name, enabled) }
    }

    /** Separate opt-in switch for YouTube -> ABS copies (default off). */
    fun onYoutubeCopyToServerToggled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setYoutubeCopyToServerEnabled(enabled) }
    }

    /** Toggle a language in the preferred set; empty set means all languages. */
    fun onToggleLanguage(tag: String) {
        viewModelScope.launch {
            val settings = settingsRepository.settings.first()
            if (tag in settings.preferredLanguages) {
                settingsRepository.removePreferredLanguage(tag)
            } else {
                settingsRepository.addPreferredLanguage(tag)
            }
        }
    }

    fun onClearLanguages() {
        viewModelScope.launch { settingsRepository.clearPreferredLanguages() }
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

    /** Show/hide a Home shelf; hiding removes the lane, never the data (M29: one edit). */
    fun onToggleShelfVisible(type: org.readaloud.app.domain.model.ShelfType, visible: Boolean) {
        viewModelScope.launch { settingsRepository.setShelfHidden(type.name, visible) }
    }

    /** Move a shelf up/down in the Home order (stable, explicit; M29: one edit). */
    fun onMoveShelf(type: org.readaloud.app.domain.model.ShelfType, up: Boolean) {
        viewModelScope.launch { settingsRepository.moveShelf(type.name, up) }
    }

    fun onRestoreShelfDefaults() {
        viewModelScope.launch {
            // ONE edit (re-check MINOR-6): hidden shelves and the custom order
            // reset together, never a half-restored shelf state.
            settingsRepository.restoreShelfDefaults()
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
            val settings = settingsRepository.settings.first()
            settingsRepository.setUpdateTypeMuted(type.name, type.name !in settings.mutedUpdateTypes)
        }
    }

    fun onUpdateDigest(digest: org.readaloud.app.domain.model.UpdateDigest) {
        viewModelScope.launch {
            settingsRepository.setUpdateDigest(digest)
            digestScheduler.reschedule()
        }
    }
}