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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SectionLabel("Default source")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SourcePreferenceOption("Auto", settings.preferredSource == SourcePreference.AUTO) {
                viewModel.onPreferredSource(SourcePreference.AUTO)
            }
            SourcePreferenceOption("LibriVox", settings.preferredSource == SourcePreference.LIBRIVOX) {
                viewModel.onPreferredSource(SourcePreference.LIBRIVOX)
            }
            SourcePreferenceOption("Akniga", settings.preferredSource == SourcePreference.AKNINGA) {
                viewModel.onPreferredSource(SourcePreference.AKNINGA)
            }
        }

        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

        SectionLabel("Default playback speed")
        ChipRow {
            SPEED_OPTIONS.forEach { speed ->
                FilterChip(
                    selected = settings.playbackSpeed == speed,
                    onClick = { viewModel.onPlaybackSpeed(speed) },
                    label = { Text("${speed}x") },
                    modifier = Modifier.testTag("${SettingsTags.SPEED_OPTION}.$speed"),
                )
            }
        }

        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

        SectionLabel("Skip interval")
        ChipRow {
            SKIP_OPTIONS.forEach { seconds ->
                FilterChip(
                    selected = settings.skipIntervalSeconds == seconds,
                    onClick = { viewModel.onSkipInterval(seconds) },
                    label = { Text("${seconds}s") },
                    modifier = Modifier.testTag("${SettingsTags.SKIP_OPTION}.$seconds"),
                )
            }
        }

        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

        SectionLabel("Download cache limit")
        ChipRow {
            CACHE_OPTIONS_GB.forEach { gb ->
                FilterChip(
                    selected = settings.cacheLimitBytes == gb * 1_000_000_000L,
                    onClick = { viewModel.onCacheLimit(gb) },
                    label = { Text("${gb} GB") },
                    modifier = Modifier.testTag("${SettingsTags.CACHE_OPTION}.$gb"),
                )
            }
        }

        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Automatic cleanup", style = MaterialTheme.typography.bodyLarge)
                Text(
                    text = "Evict oldest downloads when the cache limit is reached",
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

        SectionLabel("About")
        Text(
            text = "ReadAloud 0.1.0",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag(SettingsTags.VERSION),
        )
        Text(
            text = "English audiobooks: librivox.org\nRussian audiobooks: akniga.org",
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