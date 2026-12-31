// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.readaloud.app.R
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoveryScope
import org.readaloud.app.ui.components.LitresAuthDialog

/**
 * D02 (plan "Admissible change order"): the Discovery sources destination -
 * the existing per-provider discovery controls (unified catalogue design
 * 4.1) moved out of the Settings column into a real pushed destination, with
 * the Settings return path carried by the app shell's standard back arrow
 * (and the system back). The controls keep their exact semantics, labels and
 * test tags: the toggles write through [SettingsViewModel.onSourceToggled],
 * and the account accordions (Yandex / libro.fm / Litres / Audiobookshelf)
 * stay tied to their source rows exactly as before.
 *
 * The persisted scope follows the D02 policy: disabling the last provider
 * persists EXPLICIT empty (it survives restart), and re-enabling one provider
 * restores only that provider. While the effective scope is empty, this
 * screen says so - matching the Discover screen's manage-sources notice.
 */
@Composable
fun DiscoverySourcesScreen(
    viewModel: SettingsViewModel = hiltViewModel(),
    charts: org.readaloud.app.ui.screens.discovery.DiscoveryChartsViewModel = hiltViewModel(),
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val yandexAuthState by viewModel.yandexState.collectAsStateWithLifecycle()
    val absConnection by viewModel.connection.collectAsStateWithLifecycle()
    var yandexManualExpand by remember { mutableStateOf(false) }
    var absManualExpand by remember { mutableStateOf(false) }
    var libroFmManualExpand by remember { mutableStateOf(false) }
    val libroFmAuthState by viewModel.libroFmState.collectAsStateWithLifecycle()
    val litresAuthState by viewModel.litresState.collectAsStateWithLifecycle()
    var litresManualExpand by androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf(false)
    }
    var litresDialogOpen by androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf(false)
    }
    val libroFmLoginOutcome by viewModel.libroFmLoginOutcome.collectAsStateWithLifecycle()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.settings_sources_summary),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // D02 policy, presentation half: an empty effective scope is stated
        // here (the Discover screen shows its own manage-sources notice).
        if (DiscoveryScope.enabledSources(settings).isEmpty()) {
            Text(
                text = stringResource(R.string.settings_discovery_sources_none),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag(SettingsTags.DISCOVERY_SOURCES_NONE),
            )
        }
        listOf(
            org.readaloud.app.domain.model.ExternalProviderId.AUDIBLE to R.string.search_audible_switch,
            org.readaloud.app.domain.model.ExternalProviderId.APPLE_BOOKS to R.string.search_apple_switch,
        ).forEach { (provider, label) ->
            SourceToggleRow(
                label = stringResource(label),
                description = stringResource(R.string.search_provider_summary),
                tagSuffix = provider.name,
                enabled = provider in settings.searchProviders,
                toggleEnabled = true,
                onToggle = { viewModel.toggleSearchProvider(provider, it) },
            )
        }
        val audibleCharts by charts.enabled.collectAsStateWithLifecycle(initialValue = null)
        audibleCharts?.let { enabled ->
            SourceToggleRow(
                label = stringResource(R.string.settings_audible_charts),
                description = stringResource(R.string.settings_audible_charts_summary),
                tagSuffix = "AUDIBLE_CHARTS",
                enabled = enabled,
                toggleEnabled = true,
                onToggle = charts::toggle,
            )
        }
        // Source management (unified catalogue design 4.1): discovery
        // enablement per source. The Audiobookshelf row's toggle is independent
        // of the connection state below (design 4.2: discovery off is not
        // disconnect) and needs a configured server to be eligible.
        SourceToggleRow(
            label = stringResource(R.string.search_source_librivox),
            tagSuffix = BookSource.LIBRIVOX.name,
            enabled = DiscoveryScope.isEnabled(BookSource.LIBRIVOX, settings),
            toggleEnabled = true,
            onToggle = { viewModel.onSourceToggled(BookSource.LIBRIVOX, it) },
        )
        SourceToggleRow(
            label = stringResource(R.string.search_source_internet_archive),
            tagSuffix = BookSource.INTERNET_ARCHIVE.name,
            enabled = DiscoveryScope.isEnabled(BookSource.INTERNET_ARCHIVE, settings),
            toggleEnabled = true,
            onToggle = { viewModel.onSourceToggled(BookSource.INTERNET_ARCHIVE, it) },
        )
        SourceToggleRow(
            label = stringResource(R.string.search_source_akniga),
            tagSuffix = BookSource.AKNINGA.name,
            enabled = DiscoveryScope.isEnabled(BookSource.AKNINGA, settings),
            toggleEnabled = true,
            onToggle = { viewModel.onSourceToggled(BookSource.AKNINGA, it) },
        )
        // Opt-in source (Knigavuhe provider design 2): never part of the
        // empty-list default; the toggle persists an explicit list.
        SourceToggleRow(
            label = stringResource(R.string.search_source_knigavuhe),
            tagSuffix = BookSource.KNIGAVUHE.name,
            description = stringResource(R.string.settings_source_knigavuhe_note),
            enabled = DiscoveryScope.isEnabled(BookSource.KNIGAVUHE, settings),
            toggleEnabled = true,
            onToggle = { viewModel.onSourceToggled(BookSource.KNIGAVUHE, it) },
        )
        // Opt-in source (Yandex provider design 4, same pattern): never part
        // of the empty-list default. The sign-in/account section arrives with
        // Y2 (entitlement tier).
        SourceToggleRow(
            label = stringResource(R.string.search_source_yandex_books),
            tagSuffix = BookSource.YANDEX_BOOKS.name,
            description = stringResource(R.string.settings_source_yandex_note),
            enabled = DiscoveryScope.isEnabled(BookSource.YANDEX_BOOKS, settings),
            toggleEnabled = true,
            onToggle = { viewModel.onSourceToggled(BookSource.YANDEX_BOOKS, it) },
        )
        // Yandex account accordion (settings-source-ux option C): expanded
        // while setup is needed (not signed in / expired), a state chip once
        // signed in. Visible while signed in even when the source is off, so
        // the account stays manageable.
        val yandexEnabled = DiscoveryScope.isEnabled(BookSource.YANDEX_BOOKS, settings)
        if (yandexEnabled || yandexAuthState != org.readaloud.app.data.remote.yandex.YandexAuthManager.State.SignedOut) {
            val needsSetup = yandexAuthState != org.readaloud.app.data.remote.yandex.YandexAuthManager.State.SignedIn
            YandexSourceBlock(
                viewModel = viewModel,
                state = yandexAuthState,
                expanded = yandexManualExpand || needsSetup,
                onToggleExpand = { yandexManualExpand = !yandexManualExpand },
            )
        }
        // Opt-in source (LIBROFM provider design 4, same pattern): never part
        // of the empty-list default. The account accordion (mockup option A)
        // lives under the toggle: expanded while setup is needed, a state
        // chip once signed in.
        SourceToggleRow(
            label = stringResource(R.string.search_source_libro_fm),
            tagSuffix = BookSource.LIBRO_FM.name,
            description = stringResource(R.string.settings_source_libro_fm_note),
            enabled = DiscoveryScope.isEnabled(BookSource.LIBRO_FM, settings),
            toggleEnabled = true,
            onToggle = { viewModel.onSourceToggled(BookSource.LIBRO_FM, it) },
        )
        // libro.fm account accordion (settings-source-ux option C): expanded
        // while setup is needed (signed out / connecting / bad credentials /
        // expired) with the email+password form; a state chip once signed in.
        // Visible while signed in even when the source is off (the account
        // stays manageable).
        val libroFmEnabled = DiscoveryScope.isEnabled(BookSource.LIBRO_FM, settings)
        if (libroFmEnabled || libroFmAuthState != org.readaloud.app.data.remote.librofm.LibroFmAuthManager.State.SignedOut) {
            val libroFmNeedsSetup =
                libroFmAuthState != org.readaloud.app.data.remote.librofm.LibroFmAuthManager.State.SignedIn
            LibroFmSourceBlock(
                viewModel = viewModel,
                state = libroFmAuthState,
                loginOutcome = libroFmLoginOutcome,
                expanded = libroFmManualExpand || libroFmNeedsSetup,
                onToggleExpand = { libroFmManualExpand = !libroFmManualExpand },
            )
        }
        // Opt-in source (LITRES_PROVIDER_DESIGN 4, same pattern): never part
        // of the empty-list default. The account accordion arrives with LI4
        // (the auth surface); the toggle gates the anonymous tier alone.
        SourceToggleRow(
            label = stringResource(R.string.search_source_litres),
            tagSuffix = BookSource.LITRES.name,
            description = stringResource(R.string.settings_source_litres_note),
            enabled = DiscoveryScope.isEnabled(BookSource.LITRES, settings),
            toggleEnabled = true,
            onToggle = { viewModel.onSourceToggled(BookSource.LITRES, it) },
        )
        // Litres account accordion (settings-source-ux option C, the
        // Yandex/librofm skeleton): expanded while Connecting/SignedOut/
        // Expired with the WebView sign-in button; a state chip once
        // SignedIn. Visible while signed in even when the source is off.
        val litresEnabled = DiscoveryScope.isEnabled(BookSource.LITRES, settings)
        if (litresEnabled || litresAuthState != org.readaloud.app.data.remote.litres.LitresAuthManager.State.SignedOut) {
            val litresNeedsSetup =
                litresAuthState != org.readaloud.app.data.remote.litres.LitresAuthManager.State.SignedIn
            LitresSourceBlock(
                state = litresAuthState,
                expanded = litresManualExpand || litresNeedsSetup,
                onToggleExpand = { litresManualExpand = !litresManualExpand },
                onSignIn = {
                    litresDialogOpen = true
                    viewModel.onLitresSignIn()
                },
                onSignOut = viewModel::onLitresSignOut,
            )
        }
        if (litresDialogOpen) {
            LitresAuthDialog(
                authState = litresAuthState,
                onAuthenticated = { litresDialogOpen = false },
                onDismiss = {
                    litresDialogOpen = false
                    viewModel.onLitresSignInCancelled()
                },
            )
        }
        SourceToggleRow(
            label = stringResource(R.string.search_source_abs),
            tagSuffix = BookSource.ABS_SERVER.name,
            description = if (settings.absUrl.isNotBlank()) {
                stringResource(R.string.settings_source_connected)
            } else {
                stringResource(R.string.settings_source_not_configured)
            },
            enabled = DiscoveryScope.isEnabled(BookSource.ABS_SERVER, settings),
            toggleEnabled = settings.absUrl.isNotBlank(),
            onToggle = { viewModel.onSourceToggled(BookSource.ABS_SERVER, it) },
        )
        // Audiobookshelf connection accordion (settings-source-ux option C):
        // expanded while the server is not connected / needs re-auth, a state
        // chip once connected. Visible while connected even when discovery is
        // Account management renders UNCONDITIONALLY (design 4.2: connection
        // state is independent of discovery enablement) — an unconfigured
        // install must be able to reach the connect form. The accordion
        // auto-expands while setup is needed and stays expanded once
        // CONNECTED, so the libraries/destination controls remain visible.
        val absConfigured = settings.absUrl.isNotBlank()
        val absNeedsAttention = !absConfigured ||
            absConnection.status == org.readaloud.app.data.remote.abs.AbsConnectionStatus.UNAUTHORIZED ||
            absConnection.status == org.readaloud.app.data.remote.abs.AbsConnectionStatus.CONNECTING
        AbsSourceBlock(
            viewModel = viewModel,
            settings = settings,
            expanded = absManualExpand || absNeedsAttention ||
                absConnection.status == org.readaloud.app.data.remote.abs.AbsConnectionStatus.CONNECTED,
            onToggleExpand = { absManualExpand = !absManualExpand },
        )
        // YouTube audiobook source: opt-in, anonymous (no account accordion).
        // Owner decisions 2026-12-22: in-app NPE streaming + downloads on by opt-in;
        // ABS copy behind its own separate default-off switch.
        SourceToggleRow(
            label = stringResource(R.string.search_source_youtube),
            tagSuffix = BookSource.YOUTUBE.name,
            description = stringResource(R.string.settings_source_youtube_note),
            enabled = DiscoveryScope.isEnabled(BookSource.YOUTUBE, settings),
            toggleEnabled = true,
            onToggle = { viewModel.onSourceToggled(BookSource.YOUTUBE, it) },
        )
        Text(
            text = stringResource(R.string.settings_youtube_rights_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SourceToggleRow(
            label = stringResource(R.string.settings_youtube_copy_switch),
            tagSuffix = "YOUTUBE_COPY_TO_ABS",
            description = stringResource(R.string.settings_youtube_copy_note),
            enabled = settings.youtubeCopyToServerEnabled && settings.absUrl.isNotBlank(),
            toggleEnabled = settings.absUrl.isNotBlank(),
            onToggle = { viewModel.onYoutubeCopyToServerToggled(it) },
        )
        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
    }
}

@Composable
private fun SourceToggleRow(
    label: String,
    tagSuffix: String,
    enabled: Boolean,
    toggleEnabled: Boolean,
    description: String? = null,
    onToggle: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            if (description != null) {
                Text(
                    description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Switch(
            checked = enabled,
            onCheckedChange = onToggle,
            enabled = toggleEnabled,
            modifier = Modifier.testTag("${SettingsTags.SOURCE_TOGGLE}.$tagSuffix"),
        )
    }
}

/**
 * The Litres account accordion (LITRES_PROVIDER_DESIGN 9, mockups B/C/D):
 * the Yandex/librofm skeleton with the WebView sign-in button - the app
 * never handles credentials (LI0.4: scripted logins are rejected by the
 * store's edge; a real browser engine is the only working flow). The
 * licence/policy line is this block's footer (the review's finding 21:
 * the registry's `licenseNote` gains its first UI consumer).
 */
@Composable
private fun LitresSourceBlock(
    state: org.readaloud.app.data.remote.litres.LitresAuthManager.State,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onSignIn: () -> Unit,
    onSignOut: () -> Unit,
) {
    val signedIn = state == org.readaloud.app.data.remote.litres.LitresAuthManager.State.SignedIn
    androidx.compose.material3.Card(
        modifier = Modifier.fillMaxWidth(),
        colors = androidx.compose.material3.CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.search_source_litres),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onToggleExpand) {
                    Text(
                        stringResource(
                            if (signedIn) R.string.settings_litres_signed_in_chip
                            else R.string.settings_litres_expand,
                        ),
                    )
                }
            }
            if (expanded) {
                when (state) {
                    org.readaloud.app.data.remote.litres.LitresAuthManager.State.Expired -> Text(
                        text = stringResource(R.string.settings_litres_expired),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    org.readaloud.app.data.remote.litres.LitresAuthManager.State.Connecting -> Text(
                        text = stringResource(R.string.settings_litres_connecting),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    else -> Unit
                }
                if (!signedIn) {
                    Button(onClick = onSignIn, modifier = Modifier.fillMaxWidth().testTag(SettingsTags.LITRES_SIGN_IN)) {
                        Text(stringResource(R.string.settings_litres_sign_in))
                    }
                    Text(
                        text = stringResource(R.string.settings_litres_webview_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    TextButton(onClick = onSignOut) {
                        Text(stringResource(R.string.settings_litres_sign_out))
                    }
                }
                Text(
                    text = stringResource(R.string.settings_litres_licence),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * libro.fm account accordion (mockup option A, LIBROFM provider design 9,
 * plan L2.3): the in-app email+password form (the ABS-form precedent - NO
 * WebView; the login is one TLS password-grant POST). Expanded while setup
 * is needed (signed out / connecting / bad credentials / expired); a state
 * chip once signed in. The form states mirror the L0-verified contract:
 * BadCredentials shows "wrong email or password" (never "session expired");
 * a generic failure stays SignedOut with a form error; Connecting disables
 * the button. The password is used once and never stored (only the token).
 */
@Composable
private fun LibroFmSourceBlock(
    viewModel: SettingsViewModel,
    state: org.readaloud.app.data.remote.librofm.LibroFmAuthManager.State,
    loginOutcome: org.readaloud.app.data.remote.librofm.LibroFmAuthManager.LoginOutcome?,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
) {
    val signedIn = state == org.readaloud.app.data.remote.librofm.LibroFmAuthManager.State.SignedIn

    if (!expanded) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 28.dp, bottom = 6.dp),
        ) {
            StateChip(
                text = stringResource(
                    if (signedIn) R.string.settings_librofm_signed_in else R.string.settings_librofm_expired,
                ),
                ok = signedIn,
                onClick = onToggleExpand,
                tag = SettingsTags.LIBROFM_ACCOUNT_STATE,
            )
        }
    } else {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 28.dp, end = 12.dp, bottom = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(
                    when (state) {
                        org.readaloud.app.data.remote.librofm.LibroFmAuthManager.State.SignedIn ->
                            R.string.settings_librofm_signed_in
                        org.readaloud.app.data.remote.librofm.LibroFmAuthManager.State.Expired ->
                            R.string.settings_librofm_expired
                        org.readaloud.app.data.remote.librofm.LibroFmAuthManager.State.BadCredentials ->
                            R.string.settings_librofm_bad_credentials
                        else -> R.string.settings_librofm_signed_out
                    },
                ),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag(SettingsTags.LIBROFM_ACCOUNT_STATE),
            )
            if (state == org.readaloud.app.data.remote.librofm.LibroFmAuthManager.State.Expired) {
                Text(
                    text = stringResource(R.string.settings_librofm_expired_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            var email by remember { mutableStateOf("") }
            var password by remember { mutableStateOf("") }
            OutlinedTextField(
                value = email,
                onValueChange = { email = it },
                label = { Text(stringResource(R.string.settings_librofm_email)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text(stringResource(R.string.settings_librofm_password)) },
                singleLine = true,
                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = {
                        viewModel.onLibroFmLogin(email.trim(), password)
                        password = ""
                    },
                    enabled = state != org.readaloud.app.data.remote.librofm.LibroFmAuthManager.State.Connecting &&
                        email.isNotBlank() && password.isNotBlank(),
                    modifier = Modifier.testTag(SettingsTags.LIBROFM_SIGN_IN),
                ) {
                    Text(
                        stringResource(
                            when (state) {
                                org.readaloud.app.data.remote.librofm.LibroFmAuthManager.State.Expired ->
                                    R.string.settings_librofm_re_sign_in
                                org.readaloud.app.data.remote.librofm.LibroFmAuthManager.State.Connecting ->
                                    R.string.settings_librofm_connecting
                                else -> R.string.settings_librofm_sign_in
                            },
                        ),
                    )
                }
                if (signedIn || state == org.readaloud.app.data.remote.librofm.LibroFmAuthManager.State.Expired) {
                    OutlinedButton(
                        onClick = viewModel::onLibroFmSignOut,
                        modifier = Modifier.testTag(SettingsTags.LIBROFM_SIGN_OUT),
                    ) {
                        Text(stringResource(R.string.settings_librofm_sign_out))
                    }
                }
            }
            when {
                state == org.readaloud.app.data.remote.librofm.LibroFmAuthManager.State.BadCredentials ||
                    loginOutcome == org.readaloud.app.data.remote.librofm.LibroFmAuthManager.LoginOutcome.BAD_CREDENTIALS ->
                    Text(
                        text = stringResource(R.string.settings_librofm_bad_credentials_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                loginOutcome == org.readaloud.app.data.remote.librofm.LibroFmAuthManager.LoginOutcome.FAILED ->
                    Text(
                        text = stringResource(R.string.settings_librofm_failed_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
            }
            Text(
                text = stringResource(R.string.settings_librofm_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Yandex Books account section (plan Y2.5, ABS-section precedent): signed-in
 * state + sign-in (in-app OAuth WebView) / sign-out. The user only ever
 * enters credentials into the real Yandex page (design 1.5).
 */
/**
 * Yandex Books account accordion (plan: settings-source-ux option C) - lives
 * DIRECTLY under the source toggle. Needs setup (signed out / expired) =
 * always expanded with the sign-in action; signed in = a compact state chip
 * that re-opens the block for management (sign-out, re-auth).
 */
@Composable
private fun YandexSourceBlock(
    viewModel: SettingsViewModel,
    state: org.readaloud.app.data.remote.yandex.YandexAuthManager.State,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
) {
    var authUrl by remember { mutableStateOf<String?>(null) }
    val signedIn = state == org.readaloud.app.data.remote.yandex.YandexAuthManager.State.SignedIn

    if (!expanded) {
        // Compact state chip: tap to re-open (sign-out / re-auth).
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 28.dp, bottom = 6.dp),
        ) {
            StateChip(
                text = stringResource(
                    if (signedIn) R.string.settings_yandex_signed_in else R.string.settings_yandex_expired,
                ),
                ok = signedIn,
                onClick = onToggleExpand,
                tag = SettingsTags.YANDEX_ACCOUNT_STATE,
            )
        }
    } else {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 28.dp, end = 12.dp, bottom = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(
                    when (state) {
                        org.readaloud.app.data.remote.yandex.YandexAuthManager.State.SignedIn ->
                            R.string.settings_yandex_signed_in
                        org.readaloud.app.data.remote.yandex.YandexAuthManager.State.Expired ->
                            R.string.settings_yandex_expired
                        else -> R.string.settings_yandex_signed_out
                    },
                ),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag(SettingsTags.YANDEX_ACCOUNT_STATE),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { authUrl = viewModel.yandexAuthorizeUrl() },
                    modifier = Modifier.testTag(SettingsTags.YANDEX_SIGN_IN),
                ) {
                    Text(
                        stringResource(
                            if (signedIn) R.string.settings_yandex_re_sign_in else R.string.settings_yandex_sign_in,
                        ),
                    )
                }
                if (state != org.readaloud.app.data.remote.yandex.YandexAuthManager.State.SignedOut) {
                    OutlinedButton(
                        onClick = viewModel::onYandexSignOut,
                        modifier = Modifier.testTag(SettingsTags.YANDEX_SIGN_OUT),
                    ) {
                        Text(stringResource(R.string.settings_yandex_sign_out))
                    }
                }
            }
        }
    }

    authUrl?.let { url ->
        org.readaloud.app.ui.components.YandexAuthDialog(
            url = url,
            onRedirect = { target -> viewModel.onYandexRedirect(target) { authUrl = null } },
            onDismiss = { authUrl = null },
        )
    }
}

/**
 * Compact state chip for a source accordion (option C): tap toggles the
 * expanded management block.
 */
@Composable
private fun StateChip(
    text: String,
    ok: Boolean,
    onClick: () -> Unit,
    tag: String,
) {
    Button(
        onClick = onClick,
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        ),
        modifier = Modifier.testTag(tag),
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge)
        Text("  ▸", style = MaterialTheme.typography.labelLarge)
    }
}

/**
 * Audiobookshelf connection accordion (plan: settings-source-ux option C) -
 * lives DIRECTLY under the source toggle: the connection form is expanded
 * while the server is not connected (or the session needs renewal), and a
 * compact status chip collapses it once connected.
 */
@Composable
private fun AbsSourceBlock(
    viewModel: SettingsViewModel,
    settings: org.readaloud.app.domain.model.AppSettings,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
) {
    val connection by viewModel.connection.collectAsStateWithLifecycle()
    val configured = settings.absUrl.isNotBlank()
    val connecting = connection.status == org.readaloud.app.data.remote.abs.AbsConnectionStatus.CONNECTING

    if (!expanded) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 28.dp, bottom = 6.dp),
        ) {
            StateChip(
                text = stringResource(
                    if (connecting) R.string.settings_abs_connecting
                    else R.string.settings_abs_connected,
                    settings.absUrl,
                ),
                ok = connection.status == org.readaloud.app.data.remote.abs.AbsConnectionStatus.CONNECTED,
                onClick = onToggleExpand,
                tag = SettingsTags.ABS_STATUS,
            )
        }
        return
    }

    // Minor 9: the "Sign in again" form prefills the configured server URL.
    var url by remember(settings.absUrl) {
        mutableStateOf(if (configured) settings.absUrl else "")
    }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var libraryMenu by remember { mutableStateOf(false) }
    var folderMenu by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 28.dp, end = 12.dp, bottom = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {


        // F3.8 (M25/M26) + minor 8: the configured branch renders the REAL
        // connection status, ONE node per status text, with a "Sign in again"
        // form when the session needs renewal.
        when {
            !configured -> {
                CredentialForm(
                    url = url,
                    onUrl = { url = it },
                    user = user,
                    onUser = { user = it },
                    pass = pass,
                    onPass = { pass = it },
                    submitLabel = stringResource(R.string.settings_abs_connect),
                    onSubmit = {
                        // F3.9 (S3): credentials leave the Compose state on submit.
                        viewModel.onConnect(url, user, pass)
                        url = ""
                        user = ""
                        pass = ""
                    },
                    submitTag = SettingsTags.ABS_CONNECT,
                    statusText = null,
                )
                // The unconfigured form's failure texts sit OUTSIDE the fields,
                // tagged once (minor 8: never two ABS_STATUS nodes).
                UnconfiguredStatusText(connection.status)
            }
            connection.status == org.readaloud.app.data.remote.abs.AbsConnectionStatus.UNAUTHORIZED -> {
                // Re-check MAJOR-1: a FAILED sign-in-again must say why — the
                // one-shot failure replaces the standing "session expired"
                // text until the next attempt clears it (ONE ABS_STATUS node).
                val failureText = when (connection.lastConnectFailure) {
                    org.readaloud.app.data.remote.abs.AbsConnectFailure.BAD_CREDENTIALS ->
                        stringResource(R.string.settings_abs_bad_credentials)
                    org.readaloud.app.data.remote.abs.AbsConnectFailure.UNREACHABLE ->
                        stringResource(R.string.settings_abs_unreachable)
                    null -> stringResource(R.string.settings_abs_session_expired)
                }
                Text(
                    failureText,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag(SettingsTags.ABS_STATUS),
                )
                CredentialForm(
                    url = url,
                    onUrl = { url = it },
                    user = user,
                    onUser = { user = it },
                    pass = pass,
                    onPass = { pass = it },
                    submitLabel = stringResource(R.string.settings_abs_sign_in_again),
                    onSubmit = {
                        viewModel.onConnect(url, user, pass)
                        url = ""
                        user = ""
                        pass = ""
                    },
                    submitTag = SettingsTags.ABS_CONNECT,
                    statusText = null,
                )
            }
            else -> {
                // Minor 8: exactly one status line, one text per status.
                @Suppress("KotlinConstantConditions")
                val statusText = when (connection.status) {
                    org.readaloud.app.data.remote.abs.AbsConnectionStatus.CONNECTED ->
                        stringResource(R.string.settings_abs_connected, settings.absUrl)
                    org.readaloud.app.data.remote.abs.AbsConnectionStatus.CONNECTING ->
                        stringResource(R.string.settings_abs_connecting)
                    org.readaloud.app.data.remote.abs.AbsConnectionStatus.UNREACHABLE ->
                        stringResource(R.string.settings_abs_unreachable)
                    org.readaloud.app.data.remote.abs.AbsConnectionStatus.DISCONNECTED ->
                        stringResource(R.string.settings_abs_disconnected)
                    org.readaloud.app.data.remote.abs.AbsConnectionStatus.NEEDS_INSECURE_CONFIRM ->
                        stringResource(R.string.settings_abs_insecure_pending)
                    else -> stringResource(R.string.settings_abs_connected, settings.absUrl)
                }
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag(SettingsTags.ABS_STATUS),
                )
            }
        }
        if (configured) {
            // Library picker: shown when the server exposes more than one library.
            if (connection.libraries.size > 1) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.settings_abs_library), modifier = Modifier.weight(1f))
                    Button(onClick = { libraryMenu = true }) {
                        Text(
                            connection.libraries
                                .firstOrNull { it.id == settings.absLibraryId }?.name
                                ?: stringResource(R.string.settings_abs_pick),
                        )
                    }
                }
                DropdownMenu(expanded = libraryMenu, onDismissRequest = { libraryMenu = false }) {
                    connection.libraries.forEach { library ->
                        DropdownMenuItem(
                            text = { Text(library.name.orEmpty()) },
                            modifier = Modifier.testTag("${SettingsTags.ABS_LIBRARY}.${library.id}"),
                            onClick = {
                                libraryMenu = false
                                viewModel.onLibrarySelected(library.id)
                            },
                        )
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.settings_abs_folder), modifier = Modifier.weight(1f))
                Button(onClick = { folderMenu = true }) {
                    Text(
                        connection.libraries
                            .firstOrNull { it.id == settings.absLibraryId }
                            ?.folders?.firstOrNull { it.id == settings.absFolderId }?.fullPath
                            ?: stringResource(R.string.settings_abs_pick),
                    )
                }
            }
            DropdownMenu(expanded = folderMenu, onDismissRequest = { folderMenu = false }) {
                connection.libraries
                    .firstOrNull { it.id == settings.absLibraryId }
                    ?.folders?.forEach { folder ->
                        DropdownMenuItem(
                            text = { Text(folder.fullPath.orEmpty()) },
                            modifier = Modifier.testTag("${SettingsTags.ABS_FOLDER}.${folder.id}"),
                            onClick = {
                                folderMenu = false
                                viewModel.onFolderSelected(folder.id)
                            },
                        )
                    }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.settings_abs_wifi_only), style = MaterialTheme.typography.bodyLarge)
                    Text(
                        stringResource(R.string.settings_abs_wifi_only_summary),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = settings.absWifiOnly,
                    onCheckedChange = viewModel::onWifiOnly,
                    modifier = Modifier.testTag(SettingsTags.ABS_WIFI),
                )
            }
            OutlinedButton(
                onClick = {
                    // F3.9 (S3): credentials leave the Compose state on disconnect.
                    viewModel.onDisconnect()
                    url = ""
                    user = ""
                    pass = ""
                },
                modifier = Modifier.testTag(SettingsTags.ABS_DISCONNECT),
            ) {
                Text(stringResource(R.string.settings_abs_disconnect))
            }
        }

        SectionLabel(stringResource(R.string.settings_abs_destination))
        ChipRow {
            org.readaloud.app.domain.model.DownloadDestination.entries.forEach { dest ->
                FilterChip(
                    selected = settings.downloadDestination == dest,
                    onClick = { viewModel.onDownloadDestination(dest) },
                    label = { Text(stringResource(dest.labelRes())) },
                    modifier = Modifier.testTag("${SettingsTags.DESTINATION}.${dest.name}"),
                )
            }
        }
    }

    // D6 (plan F3.3): the TLS handshake failed on the entered https URL; ask
    // before falling back to plain http.
    if (connection.status == org.readaloud.app.data.remote.abs.AbsConnectionStatus.NEEDS_INSECURE_CONFIRM) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = viewModel::onCancelInsecureConnect,
            title = { Text(stringResource(R.string.settings_abs_insecure_title)) },
            text = { Text(stringResource(R.string.settings_abs_insecure_text)) },
            confirmButton = {
                TextButton(onClick = viewModel::onConnectInsecure) {
                    Text(stringResource(R.string.settings_abs_insecure_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::onCancelInsecureConnect) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
            modifier = Modifier.testTag(SettingsTags.ABS_INSECURE_DIALOG),
        )
    }

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = onToggleExpand) {
            Text(stringResource(R.string.settings_source_collapse))
        }
    }
}

/**
 * The shared server-URL / username / password form (F3.9, S3): the password
 * field is masked, the URL field offers URI input, and the caller clears the
 * state on submit.
 */
@Composable
private fun CredentialForm(
    url: String,
    onUrl: (String) -> Unit,
    user: String,
    onUser: (String) -> Unit,
    pass: String,
    onPass: (String) -> Unit,
    submitLabel: String,
    onSubmit: () -> Unit,
    submitTag: String,
    statusText: String?,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = url,
            onValueChange = onUrl,
            label = { Text(stringResource(R.string.settings_abs_url)) },
            singleLine = true,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Uri,
            ),
            modifier = Modifier.fillMaxWidth().testTag(SettingsTags.ABS_URL),
        )
        OutlinedTextField(
            value = user,
            onValueChange = onUser,
            label = { Text(stringResource(R.string.settings_abs_user)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag(SettingsTags.ABS_USER),
        )
        OutlinedTextField(
            value = pass,
            onValueChange = onPass,
            label = { Text(stringResource(R.string.settings_abs_pass)) },
            singleLine = true,
            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Password,
            ),
            modifier = Modifier.fillMaxWidth().testTag(SettingsTags.ABS_PASS),
        )
        Button(
            onClick = onSubmit,
            modifier = Modifier.testTag(submitTag),
        ) {
            Text(submitLabel)
        }
        statusText?.let { text ->
            Text(
                text,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag(SettingsTags.ABS_STATUS),
            )
        }
    }
}

/**
 * Failure/connecting status texts of the UNCONFIGURED form (minor 8): exactly
 * one ABS_STATUS-tagged node at any time.
 */
@Composable
private fun UnconfiguredStatusText(status: org.readaloud.app.data.remote.abs.AbsConnectionStatus) {
    when (status) {
        org.readaloud.app.data.remote.abs.AbsConnectionStatus.UNAUTHORIZED -> Text(
            stringResource(R.string.settings_abs_bad_credentials),
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.testTag(SettingsTags.ABS_STATUS),
        )
        org.readaloud.app.data.remote.abs.AbsConnectionStatus.UNREACHABLE -> Text(
            stringResource(R.string.settings_abs_unreachable),
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.testTag(SettingsTags.ABS_STATUS),
        )
        org.readaloud.app.data.remote.abs.AbsConnectionStatus.CONNECTING -> Text(
            stringResource(R.string.settings_abs_connecting),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag(SettingsTags.ABS_STATUS),
        )
        org.readaloud.app.data.remote.abs.AbsConnectionStatus.NEEDS_INSECURE_CONFIRM -> Text(
            stringResource(R.string.settings_abs_insecure_pending),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag(SettingsTags.ABS_STATUS),
        )
        else -> Unit
    }
}

private fun org.readaloud.app.domain.model.DownloadDestination.labelRes(): Int = when (this) {
    org.readaloud.app.domain.model.DownloadDestination.ASK -> R.string.settings_dest_ask
    org.readaloud.app.domain.model.DownloadDestination.DEVICE -> R.string.settings_dest_device
    org.readaloud.app.domain.model.DownloadDestination.SERVER -> R.string.settings_dest_server
    org.readaloud.app.domain.model.DownloadDestination.BOTH -> R.string.settings_dest_both
}

/** The same account controls as Settings, restricted to the selected recording's provider. */
@Composable
internal fun RecordingAccountDialog(
    source: BookSource,
    onDismiss: () -> Unit,
    onCheckAccess: () -> Unit,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val yandex by viewModel.yandexState.collectAsStateWithLifecycle()
    val libro by viewModel.libroFmState.collectAsStateWithLifecycle()
    val litres by viewModel.litresState.collectAsStateWithLifecycle()
    val abs by viewModel.connection.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    var litresSignIn by remember { mutableStateOf(false) }
    var expanded by remember(source) { mutableStateOf(true) }
    val toggle = { expanded = !expanded }
    val connected = when (source) {
        BookSource.YANDEX_BOOKS -> yandex == org.readaloud.app.data.remote.yandex.YandexAuthManager.State.SignedIn
        BookSource.LIBRO_FM -> libro == org.readaloud.app.data.remote.librofm.LibroFmAuthManager.State.SignedIn
        BookSource.LITRES -> litres == org.readaloud.app.data.remote.litres.LitresAuthManager.State.SignedIn
        BookSource.ABS_SERVER -> abs.status == org.readaloud.app.data.remote.abs.AbsConnectionStatus.CONNECTED
        else -> return
    }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(org.readaloud.app.ui.screens.search.sourceLabelRes(source))) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                when (source) {
                    BookSource.YANDEX_BOOKS -> YandexSourceBlock(viewModel, yandex, expanded, toggle)
                    BookSource.LIBRO_FM -> {
                        val outcome by viewModel.libroFmLoginOutcome.collectAsStateWithLifecycle()
                        LibroFmSourceBlock(viewModel, libro, outcome, expanded, toggle)
                    }
                    BookSource.LITRES -> LitresSourceBlock(
                        state = litres,
                        expanded = expanded,
                        onToggleExpand = toggle,
                        onSignIn = {
                            litresSignIn = true
                            viewModel.onLitresSignIn()
                        },
                        onSignOut = viewModel::onLitresSignOut,
                    )
                    BookSource.ABS_SERVER -> AbsSourceBlock(viewModel, settings, expanded, toggle)
                    else -> Unit
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onCheckAccess,
                enabled = connected,
                modifier = Modifier.testTag("discoveryBook.checkAccess"),
            ) {
                Text(stringResource(R.string.discovery_book_check_access))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
    if (litresSignIn) {
        LitresAuthDialog(
            authState = litres,
            onAuthenticated = { litresSignIn = false },
            onDismiss = {
                litresSignIn = false
                viewModel.onLitresSignInCancelled()
            },
        )
    }
}
