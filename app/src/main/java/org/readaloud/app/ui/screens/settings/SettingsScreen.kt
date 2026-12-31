// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.settings

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.TextButton
import org.readaloud.app.ui.screens.home.titleRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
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
import org.readaloud.app.BuildConfig
import org.readaloud.app.data.notifications.NotificationPermissionAction
import org.readaloud.app.data.notifications.UpdateNotificationRules
import org.readaloud.app.domain.model.LanguageTags
import org.readaloud.app.domain.model.NarrationPreference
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
    const val LITRES_SIGN_IN = "settings.litresSignIn"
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
    // D02: the Settings row that opens the Discovery sources destination,
    // and the empty-scope notice inside that destination.
    const val SOURCE_PRIORITY_ROW = "settings.sourcePriority"
    const val DISCOVERY_SOURCES_ROW = "settings.discoverySources"
    const val DISCOVERY_SOURCES_NONE = "settings.discoverySources.none"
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
    const val ABOUT_SOURCE_CODE = "about.sourceCode"
    const val ABOUT_LICENSES = "about.licenses"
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
    onOpenDiscoverySources: () -> Unit = {},
    onOpenSourcePriority: () -> Unit,
    onOpenProfiles: () -> Unit = {},
    onOpenBackup: () -> Unit = {},
    onOpenLicenses: () -> Unit = {},
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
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
        // D02 (plan "Admissible change order"): Discovery sources is a real
        // Settings destination. The row opens it; the provider toggles and
        // the account accordions live there (DiscoverySourcesScreen), and
        // the shell's back arrow returns to this exact position (acceptance
        // D02.2: open the exact destination, return to the same spot).
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onOpenDiscoverySources)
                .testTag(SettingsTags.DISCOVERY_SOURCES_ROW)
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.settings_discovery_sources),
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    text = stringResource(R.string.settings_sources_summary),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = stringResource(R.string.settings_discovery_sources),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth()
                .clickable(onClick = onOpenSourcePriority)
                .testTag(SettingsTags.SOURCE_PRIORITY_ROW)
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.source_priority_title),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyLarge,
            )
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
        }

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
        TextButton(onClick = onOpenBackup, modifier = Modifier.testTag("settings.backup")) {
            Text(stringResource(R.string.backup_title))
        }
        TextButton(onClick = onOpenProfiles, modifier = Modifier.testTag("settings.discovery.profiles")) {
            Text(stringResource(R.string.profiles_manage))
        }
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
                favourites = settings.discoveryFavourites,
                onSave = { ids, favourites ->
                    viewModel.onSaveInterests(ids, favourites)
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
        TextButton(
            onClick = {
                catching {
                    context.startActivity(releaseSourceCustomTabIntent(BuildConfig.VERSION_NAME))
                }
            },
            modifier = Modifier.testTag(SettingsTags.ABOUT_SOURCE_CODE),
        ) {
            Text(stringResource(R.string.uix_srv_source_code))
        }
        TextButton(
            onClick = onOpenLicenses,
            modifier = Modifier.testTag(SettingsTags.ABOUT_LICENSES),
        ) {
            Text(stringResource(R.string.ui_licenses))
        }
        Text(
            text = stringResource(R.string.uix_non_affil),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * Dependency-free Custom Tabs intent: the support-session and URL-bar-hiding
 * extras are the stable protocol consumed by Custom Tabs providers.
 */
internal fun releaseSourceCustomTabIntent(versionName: String): Intent {
    val tag = "v$versionName"
    val archiveUrl = "https://github.com/musorai/ReadAloud/releases/download/" +
        "$tag/readaloud-$tag-source.tar.gz"
    val customTabsExtras = Bundle().apply {
        putBinder("android.support.customtabs.extra.SESSION", null)
    }
    return Intent(Intent.ACTION_VIEW, Uri.parse(archiveUrl)).apply {
        putExtras(customTabsExtras)
        putExtra("android.support.customtabs.extra.ENABLE_URLBAR_HIDING", true)
    }
}

@Composable
internal fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
internal fun ChipRow(content: @Composable () -> Unit) {
    androidx.compose.foundation.layout.FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        content()
    }
}

/**
 * Shelf preferences (plan Task 11.x): show/hide and reorder the Home lanes.
 * Hiding removes the lane, never the data; restore returns to the defaults.
 */
private val SHELF_PREF_TYPES = listOf(
    org.readaloud.app.domain.model.ShelfType.CONTINUE_LISTENING,
    org.readaloud.app.domain.model.ShelfType.CONTINUE_SERIES,
    org.readaloud.app.domain.model.ShelfType.RECOMMENDED,
    org.readaloud.app.domain.model.ShelfType.POPULAR,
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
