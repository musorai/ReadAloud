package org.readaloud.app.ui.screens.settings

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.TextButton
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import org.readaloud.app.ui.screens.home.titleRes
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.readaloud.app.R
import org.readaloud.app.data.notifications.NotificationPermissionAction
import org.readaloud.app.data.notifications.UpdateNotificationRules
import org.readaloud.app.domain.model.LanguageTags
import org.readaloud.app.domain.model.NarrationPreference
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoveryScope
import org.readaloud.app.domain.model.SourcePreference
import org.readaloud.app.util.catching

// Test tags follow the Phase 7 convention: screen.control
object SettingsTags {
    const val SOURCE_TOGGLE = "settings.sourceToggle"
    const val SPEED_OPTION = "settings.speed"
    const val SKIP_OPTION = "settings.skip"
    const val CACHE_OPTION = "settings.cache"
    const val AUTO_CLEANUP = "settings.autoCleanup"
    const val VERSION = "settings.version"
    const val ABS_URL = "settings.absUrl"
    const val YANDEX_ACCOUNT_STATE = "settings.yandexAccountState"
    const val YANDEX_SIGN_IN = "settings.yandexSignIn"
    const val YANDEX_SIGN_OUT = "settings.yandexSignOut"
    const val LIBROFM_ACCOUNT_STATE = "settings.librofmAccountState"
    const val LIBROFM_SIGN_IN = "settings.librofmSignIn"
    const val LIBROFM_SIGN_OUT = "settings.librofmSignOut"
    const val ABS_USER = "settings.absUser"
    const val ABS_PASS = "settings.absPass"
    const val ABS_CONNECT = "settings.absConnect"
    const val ABS_DISCONNECT = "settings.absDisconnect"
    const val ABS_STATUS = "settings.absStatus"
    const val ABS_INSECURE_DIALOG = "settings.absInsecureDialog"
    const val ABS_LIBRARY = "settings.absLibrary"
    const val ABS_FOLDER = "settings.absFolder"
    const val ABS_WIFI = "settings.absWifi"
    const val DESTINATION = "settings.destination"
    const val LANGUAGE_OPTION = "settings.language"
    const val LANGUAGE_CLEAR = "settings.languageClear"
    const val NARRATION_OPTION = "settings.narration"
    const val ENRICHMENT = "settings.enrichment"
    // Discovery section (discovery design "Settings and migration").
    const val DISCOVERY_SEARCH_EXTERNAL = "settings.discovery.searchExternal"
    const val DISCOVERY_EXTERNAL_IN_RECS = "settings.discovery.externalInRecs"
    const val DISCOVERY_STOREFRONT = "settings.discovery.storefront"
    const val DISCOVERY_EDIT_INTERESTS = "settings.discovery.editInterests"
    const val SHELF_TOGGLE = "settings.shelfToggle"
    const val SHELF_UP = "settings.shelfUp"
    const val SHELF_DOWN = "settings.shelfDown"
    const val SHELF_RESTORE = "settings.shelfRestore"
    const val UPDATE_NOTIFICATIONS = "settings.updateNotifications"
    const val MUTE_TYPE = "settings.muteType"
    const val DIGEST_OPTION = "settings.digest"

    /** M49: the denied-permission hint and its link to the system settings. */
    const val NOTIFICATION_PERMISSION_HINT = "settings.notificationPermissionHint"
    const val NOTIFICATION_SETTINGS = "settings.notificationSettings"
}

private val SPEED_OPTIONS = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
private val SKIP_OPTIONS = listOf(10, 30, 60)
private val CACHE_OPTIONS_GB = listOf(1L, 2L, 5L, 10L)

// Filter choices for the language preference. This is a convenience set of common
// source languages, not a claim of full catalogue coverage; the product doc warns
// against hardcoding approximate counts, so the UI labels these as filters.
private val LANGUAGE_OPTIONS = listOf("en", "de", "fr", "ru", "es", "it", "pt", "ja", "zh")

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel = hiltViewModel(),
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
    val context = LocalContext.current
    // Read the installed version from the package so the About section can never
    // drift from the build it ships in (it was hardcoded once and went stale).
    val appVersion = remember {
        catching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrDefault("").orEmpty()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SectionLabel(stringResource(R.string.settings_sources_title))
        Text(
            text = stringResource(R.string.settings_sources_summary),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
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
            org.readaloud.app.ui.components.LitresAuthDialog(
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

        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

        SectionLabel(stringResource(R.string.settings_languages))
        Text(
            text = if (settings.preferredLanguages.isEmpty()) {
                stringResource(R.string.settings_languages_all)
            } else {
                settings.preferredLanguages.joinToString(", ") { LanguageTags.displayName(it) ?: it }
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ChipRow {
            LANGUAGE_OPTIONS.forEach { tag ->
                FilterChip(
                    selected = tag in settings.preferredLanguages,
                    onClick = { viewModel.onToggleLanguage(tag) },
                    label = { Text(LanguageTags.displayName(tag) ?: tag) },
                    modifier = Modifier.testTag("${SettingsTags.LANGUAGE_OPTION}.$tag"),
                )
            }
            if (settings.preferredLanguages.isNotEmpty()) {
                FilterChip(
                    selected = false,
                    onClick = { viewModel.onClearLanguages() },
                    label = { Text(stringResource(R.string.settings_languages_all)) },
                    modifier = Modifier.testTag(SettingsTags.LANGUAGE_CLEAR),
                )
            }
        }

        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

        SectionLabel(stringResource(R.string.settings_narration))
        ChipRow {
            NarrationPreference.entries.forEach { pref ->
                FilterChip(
                    selected = settings.narrationPreference == pref,
                    onClick = { viewModel.onNarrationPreference(pref) },
                    label = {
                        Text(
                            stringResource(
                                if (pref == NarrationPreference.HUMAN_ONLY) {
                                    R.string.settings_narration_human_only
                                } else {
                                    R.string.settings_narration_any
                                },
                            ),
                        )
                    },
                    modifier = Modifier.testTag("${SettingsTags.NARRATION_OPTION}.$pref"),
                )
            }
        }

        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

        SectionLabel(stringResource(R.string.settings_default_speed))
        ChipRow {
            SPEED_OPTIONS.forEach { speed ->
                FilterChip(
                    selected = settings.playbackSpeed == speed,
                    onClick = { viewModel.onPlaybackSpeed(speed) },
                    label = { Text(stringResource(R.string.settings_speed_x, speed.toString())) },
                    modifier = Modifier.testTag("${SettingsTags.SPEED_OPTION}.$speed"),
                )
            }
        }

        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

        SectionLabel(stringResource(R.string.settings_skip_interval))
        ChipRow {
            SKIP_OPTIONS.forEach { seconds ->
                FilterChip(
                    selected = settings.skipIntervalSeconds == seconds,
                    onClick = { viewModel.onSkipInterval(seconds) },
                    label = { Text(stringResource(R.string.settings_seconds, seconds)) },
                    modifier = Modifier.testTag("${SettingsTags.SKIP_OPTION}.$seconds"),
                )
            }
        }

        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

        SectionLabel(stringResource(R.string.settings_cache_limit))
        ChipRow {
            CACHE_OPTIONS_GB.forEach { gb ->
                FilterChip(
                    selected = settings.cacheLimitBytes == gb * 1_000_000_000L,
                    onClick = { viewModel.onCacheLimit(gb) },
                    label = { Text(stringResource(R.string.settings_gb, gb)) },
                    modifier = Modifier.testTag("${SettingsTags.CACHE_OPTION}.$gb"),
                )
            }
        }

        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.settings_auto_cleanup), style = MaterialTheme.typography.bodyLarge)
                Text(
                    text = stringResource(R.string.settings_auto_cleanup_summary),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = settings.autoCleanup,
                onCheckedChange = viewModel::onAutoCleanup,
                modifier = Modifier.testTag(SettingsTags.AUTO_CLEANUP),
            )
        }

        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

        // Phase 16: opt-in metadata enrichment. Off by default; the summary
        // states exactly what leaves the device when it is on.
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.settings_enrichment), style = MaterialTheme.typography.bodyLarge)
                Text(
                    text = stringResource(R.string.settings_enrichment_summary),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = settings.enrichmentEnabled,
                onCheckedChange = viewModel::onEnrichment,
                modifier = Modifier.testTag(SettingsTags.ENRICHMENT),
            )
        }

        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

        ShelfPrefsSection(viewModel = viewModel, settings = settings)

        // Discovery (discovery design "Settings and migration"): the switches
        // and marketplace that govern external search and the For-you
        // composition. The interests editor shares the Home sheet.
        var showInterestSheet by remember { mutableStateOf(false) }
        SectionLabel(stringResource(R.string.settings_discovery))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.settings_discovery_search_external),
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    text = stringResource(R.string.settings_discovery_search_external_summary),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = settings.searchExternalServices,
                onCheckedChange = viewModel::onSearchExternal,
                modifier = Modifier.testTag(SettingsTags.DISCOVERY_SEARCH_EXTERNAL),
            )
        }
        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.settings_discovery_external_in_recs),
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    text = stringResource(R.string.settings_discovery_external_in_recs_summary),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = settings.includeExternalInRecommendations,
                onCheckedChange = viewModel::onIncludeExternalInRecommendations,
                modifier = Modifier.testTag(SettingsTags.DISCOVERY_EXTERNAL_IN_RECS),
            )
        }
        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
        Text(
            text = stringResource(R.string.settings_discovery_storefront),
            style = MaterialTheme.typography.bodyLarge,
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf(
                "AUTO" to stringResource(R.string.settings_storefront_auto),
                "US" to "US",
                "GB" to "GB",
                "RU" to "RU",
            ).forEach { (code, label) ->
                FilterChip(
                    selected = settings.discoveryStorefront == code ||
                        (code == "AUTO" && settings.discoveryStorefront == "AUTO"),
                    onClick = { viewModel.onStorefront(code) },
                    label = { Text(label) },
                    modifier = Modifier.testTag(
                        "${SettingsTags.DISCOVERY_STOREFRONT}.$code",
                    ),
                )
            }
        }
        TextButton(
            onClick = { showInterestSheet = true },
            modifier = Modifier.testTag(SettingsTags.DISCOVERY_EDIT_INTERESTS),
        ) {
            Text(stringResource(R.string.settings_discovery_edit_interests))
        }
        if (showInterestSheet) {
            org.readaloud.app.ui.components.InterestSheet(
                selected = settings.discoveryInterestGenreIds,
                onSave = { ids ->
                    viewModel.onSaveInterests(ids)
                    showInterestSheet = false
                },
                onDismiss = { showInterestSheet = false },
            )
        }
        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

        UpdateNotificationsSection(viewModel = viewModel, settings = settings)

        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))


        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

        SectionLabel(stringResource(R.string.settings_about))
        Text(
            text = stringResource(R.string.settings_version, appVersion),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag(SettingsTags.VERSION),
        )
        Text(
            text = stringResource(R.string.settings_sources),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
private fun ChipRow(content: @Composable () -> Unit) {
    androidx.compose.foundation.layout.FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        content()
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
 * Shelf preferences (plan Task 11.x): show/hide and reorder the Home lanes.
 * Hiding removes the lane, never the data; restore returns to the defaults.
 */
private val SHELF_PREF_TYPES = listOf(
    org.readaloud.app.domain.model.ShelfType.CONTINUE_LISTENING,
    org.readaloud.app.domain.model.ShelfType.CONTINUE_SERIES,
    org.readaloud.app.domain.model.ShelfType.RECENTLY_AVAILABLE,
    org.readaloud.app.domain.model.ShelfType.RECOMMENDED,
    org.readaloud.app.domain.model.ShelfType.SAVED_SEARCH,
    org.readaloud.app.domain.model.ShelfType.EXPLORE_GENRES,
)

@Composable
private fun ShelfPrefsSection(
    viewModel: SettingsViewModel,
    settings: org.readaloud.app.domain.model.AppSettings,
) {
    SectionLabel(stringResource(R.string.settings_shelves))
    val order = settings.shelfOrder.ifEmpty {
        org.readaloud.app.domain.model.DEFAULT_SHELF_ORDER.map { it.name }
    }
    SHELF_PREF_TYPES.forEach { type ->
        val index = order.indexOf(type.name)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(type.titleRes()),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = { viewModel.onMoveShelf(type, up = true) },
                enabled = index > 0,
                modifier = Modifier.testTag("${SettingsTags.SHELF_UP}.${type.name}"),
            ) {
                Icon(
                    imageVector = androidx.compose.material.icons.Icons.Filled.ArrowUpward,
                    contentDescription = stringResource(R.string.settings_shelf_up),
                )
            }
            IconButton(
                onClick = { viewModel.onMoveShelf(type, up = false) },
                enabled = index in 0 until order.lastIndex,
                modifier = Modifier.testTag("${SettingsTags.SHELF_DOWN}.${type.name}"),
            ) {
                Icon(
                    imageVector = androidx.compose.material.icons.Icons.Filled.ArrowDownward,
                    contentDescription = stringResource(R.string.settings_shelf_down),
                )
            }
            Switch(
                checked = type.name !in settings.hiddenShelves,
                onCheckedChange = { viewModel.onToggleShelfVisible(type, it) },
                modifier = Modifier.testTag("${SettingsTags.SHELF_TOGGLE}.${type.name}"),
            )
        }
    }
    TextButton(
        onClick = viewModel::onRestoreShelfDefaults,
        modifier = Modifier.testTag(SettingsTags.SHELF_RESTORE),
    ) {
        Text(stringResource(R.string.settings_shelf_restore))
    }
}

/**
 * Update notification controls (plan Task 15.3): opt-in master switch,
 * per-type mutes, and the digest cadence. The in-app feed is unaffected by
 * every control here.
 *
 * M49: enabling on Android 13+ requests POST_NOTIFICATIONS with the system
 * dialog; a denial (or returning from system settings without granting)
 * leaves a hint with a link to the app's notification settings. The pure
 * decision lives in [UpdateNotificationRules] and is JVM-tested.
 */
@Composable
private fun UpdateNotificationsSection(
    viewModel: SettingsViewModel,
    settings: org.readaloud.app.domain.model.AppSettings,
) {
    val context = LocalContext.current
    var permissionDenied by remember { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        permissionDenied =
            UpdateNotificationRules.permissionActionAfterRequest(Build.VERSION.SDK_INT, granted) ==
                NotificationPermissionAction.OFFER_SETTINGS
    }
    // Returning from the system settings re-checks the grant on every resume:
    // a permission granted there dismisses the hint without touching the
    // toggle again. The check reads the CURRENT permission state (never a
    // captured composition value); the hint itself is gated on the toggle
    // being on, so an unconditional write here is safe when it is off.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                permissionDenied = !notificationPermissionGranted(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    SectionLabel(stringResource(R.string.settings_update_notifications))
    Text(
        text = stringResource(R.string.settings_update_notifications_summary),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 8.dp),
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.settings_update_notifications),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f),
        )
        Switch(
            checked = settings.updateNotificationsEnabled,
            onCheckedChange = { enabled ->
                viewModel.onUpdateNotifications(enabled)
                if (enabled) {
                    when (
                        UpdateNotificationRules.permissionActionOnEnable(
                            Build.VERSION.SDK_INT,
                            notificationPermissionGranted(context),
                        )
                    ) {
                        // The lint-visible SDK guard (the constant is API 33);
                        // permissionActionOnEnable already decided REQUEST.
                        NotificationPermissionAction.REQUEST -> if (
                            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                        ) {
                            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                        // Granted (or the request answered): any earlier hint
                        // is stale.
                        NotificationPermissionAction.NONE -> permissionDenied = false
                        // Android 10-12 with notifications blocked in system
                        // settings: there is nothing to request, so the hint
                        // shows right here - matching what the next ON_RESUME
                        // re-check would say.
                        NotificationPermissionAction.OFFER_SETTINGS -> permissionDenied = true
                    }
                } else {
                    permissionDenied = false
                }
            },
            modifier = Modifier.testTag(SettingsTags.UPDATE_NOTIFICATIONS),
        )
    }
    if (settings.updateNotificationsEnabled && permissionDenied) {
        Text(
            text = stringResource(R.string.settings_notifications_permission_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .padding(top = 4.dp)
                .testTag(SettingsTags.NOTIFICATION_PERMISSION_HINT),
        )
        TextButton(
            onClick = { openNotificationSettings(context) },
            modifier = Modifier.testTag(SettingsTags.NOTIFICATION_SETTINGS),
        ) {
            Text(stringResource(R.string.settings_notifications_open_settings))
        }
    }
    if (settings.updateNotificationsEnabled) {
        // Per-type controls mute notifications only; feed rows always remain.
        org.readaloud.app.domain.model.FollowEntityType.entries.forEach { type ->
            ChipRow {
                FilterChip(
                    selected = type.name !in settings.mutedUpdateTypes,
                    onClick = { viewModel.onToggleMutedUpdateType(type) },
                    label = { Text(stringResource(type.typeLabelRes())) },
                    modifier = Modifier.testTag("${SettingsTags.MUTE_TYPE}.${type.name}"),
                )
            }
        }
        Text(
            text = stringResource(R.string.settings_digest),
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
        )
        ChipRow {
            org.readaloud.app.domain.model.UpdateDigest.entries.forEach { digest ->
                FilterChip(
                    selected = settings.updateDigest == digest,
                    onClick = { viewModel.onUpdateDigest(digest) },
                    label = { Text(stringResource(digest.labelRes())) },
                    modifier = Modifier.testTag("${SettingsTags.DIGEST_OPTION}.${digest.name}"),
                )
            }
        }
    }
}

/**
 * True when the app may post notifications. Read from the notification
 * manager (not just the runtime permission): it also answers false when the
 * listener switched the app's notifications off in system settings on an
 * older API level, which is exactly the state the hint should describe.
 */
private fun notificationPermissionGranted(context: Context): Boolean =
    NotificationManagerCompat.from(context).areNotificationsEnabled()

/**
 * The system page holding this app's notification switch (M49's link target).
 * Falls back to the app's system-settings page when the dedicated screen is
 * unavailable (some OEM builds) or the launch fails.
 */
private fun openNotificationSettings(context: Context) {
    val opened = catching {
        context.startActivity(
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
        )
        true
    }.getOrDefault(false)
    if (!opened) {
        catching {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                    .setData(Uri.fromParts("package", context.packageName, null)),
            )
        }
    }
}

/** Reuse the following/entity labels for consistency. */
private fun org.readaloud.app.domain.model.FollowEntityType.typeLabelRes(): Int = when (this) {
    org.readaloud.app.domain.model.FollowEntityType.AUTHOR -> R.string.following_type_authors
    org.readaloud.app.domain.model.FollowEntityType.SERIES -> R.string.following_type_series
    org.readaloud.app.domain.model.FollowEntityType.NARRATOR -> R.string.following_type_narrators
    org.readaloud.app.domain.model.FollowEntityType.GENRE -> R.string.following_type_genres
    org.readaloud.app.domain.model.FollowEntityType.AVAILABILITY_FOUND ->
        R.string.following_type_availability
}

private fun org.readaloud.app.domain.model.UpdateDigest.labelRes(): Int = when (this) {
    org.readaloud.app.domain.model.UpdateDigest.OFF -> R.string.settings_digest_off
    org.readaloud.app.domain.model.UpdateDigest.DAILY -> R.string.settings_digest_daily
    org.readaloud.app.domain.model.UpdateDigest.WEEKLY -> R.string.settings_digest_weekly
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
/**
 * The Litres account accordion (LITRES_PROVIDER_DESIGN 9, mockups B/C/D):
 * the Yandex/librofm skeleton with the WebView sign-in button - the app
 * never handles credentials (LI0.4: scripted logins are rejected by the
 * store's edge; a real browser engine is the only working flow). The
 * licence/policy line is this block's footer (the review's finding 21:
 * the registry's `licenseNote` gains its first UI consumer).
 */
@androidx.compose.runtime.Composable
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
                androidx.compose.material3.TextButton(onClick = onToggleExpand) {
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
                    androidx.compose.material3.Button(onClick = onSignIn, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.settings_litres_sign_in))
                    }
                    Text(
                        text = stringResource(R.string.settings_litres_webview_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    androidx.compose.material3.TextButton(onClick = onSignOut) {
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