package org.readaloud.app.ui.screens.settings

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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.readaloud.app.R
import org.readaloud.app.domain.model.SourcePreference

// Test tags follow the Phase 7 convention: screen.control
object SettingsTags {
    const val SOURCE_OPTION = "settings.source"
    const val SPEED_OPTION = "settings.speed"
    const val SKIP_OPTION = "settings.skip"
    const val CACHE_OPTION = "settings.cache"
    const val AUTO_CLEANUP = "settings.autoCleanup"
    const val VERSION = "settings.version"
}

private val SPEED_OPTIONS = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
private val SKIP_OPTIONS = listOf(10, 30, 60)
private val CACHE_OPTIONS_GB = listOf(1L, 2L, 5L, 10L)

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // Read the installed version from the package so the About section can never
    // drift from the build it ships in (it was hardcoded once and went stale).
    val appVersion = remember {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull().orEmpty()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SectionLabel(stringResource(R.string.settings_default_source))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SourcePreferenceOption(
                stringResource(R.string.settings_source_auto),
                settings.preferredSource == SourcePreference.AUTO,
            ) { viewModel.onPreferredSource(SourcePreference.AUTO) }
            SourcePreferenceOption(
                stringResource(R.string.search_source_librivox),
                settings.preferredSource == SourcePreference.LIBRIVOX,
            ) { viewModel.onPreferredSource(SourcePreference.LIBRIVOX) }
            SourcePreferenceOption(
                stringResource(R.string.search_source_akniga),
                settings.preferredSource == SourcePreference.AKNINGA,
            ) { viewModel.onPreferredSource(SourcePreference.AKNINGA) }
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
    ) {
        content()
    }
}

@Composable
private fun SourcePreferenceOption(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) },
        modifier = Modifier.testTag("${SettingsTags.SOURCE_OPTION}.$label"),
    )
}