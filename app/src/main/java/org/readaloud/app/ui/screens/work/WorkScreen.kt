// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.work

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.readaloud.app.R
import org.readaloud.app.domain.model.MetadataAvailability

object WorkTags {
    const val TITLE = "work.title"
    const val AUTHOR = "work.author"
    const val YEAR = "work.year"
    const val PROVENANCE = "work.provenance"
    const val AVAILABILITY = "work.availability"
    const val CHECK_AVAILABILITY = "work.checkAvailability"
    const val FIND_AUDIOBOOK = "work.findAudiobook"
    const val NO_PLAY_NOTICE = "work.noPlayNotice"
    const val LOADING = "work.loading"
    const val TRACK = "work.track"
}

/**
 * The metadata-only work page (unified catalogue design 5.4): bibliographic
 * identity, provenance and the three-state availability, plus explicit
 * Check availability / Find audiobook actions. No play, resume, download,
 * copy, narrator, duration or progress affordances exist here: a
 * bibliographic record is never presented as playable audio.
 */
@Composable
fun WorkScreen(
    onFindBook: (title: String) -> Unit,
    viewModel: WorkViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = viewModel.title,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.testTag(WorkTags.TITLE),
        )
        if (viewModel.author.isNotBlank()) {
            Text(
                text = viewModel.author,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(WorkTags.AUTHOR),
            )
        }
        if (viewModel.year != null) {
            Text(
                text = stringResource(R.string.work_first_published, viewModel.year!!),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag(WorkTags.YEAR),
            )
        }
        Text(
            text = stringResource(R.string.work_provenance, providerLabel(viewModel.provider)),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag(WorkTags.PROVENANCE),
        )

        // The explicit no-play statement: metadata-only means exactly that.
        Text(
            text = stringResource(R.string.work_no_play),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .padding(top = 8.dp)
                .testTag(WorkTags.NO_PLAY_NOTICE),
        )

        // Three-state availability; a timeout or failure is incompleteness,
        // never unavailability, and retry is always offered.
        if (state.loading) {
            CircularProgressIndicator(
                modifier = Modifier
                    .padding(top = 8.dp)
                    .testTag(WorkTags.LOADING),
            )
        } else {
            Text(
                text = stringResource(
                    when (state.availability) {
                        MetadataAvailability.FOUND_IN_SOURCES ->
                            R.string.work_available_in_sources
                        MetadataAvailability.NONE_IN_SOURCES ->
                            R.string.work_none_in_sources
                        MetadataAvailability.UNKNOWN ->
                            R.string.work_availability_unknown
                    },
                ),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier
                    .padding(top = 8.dp)
                    .testTag(WorkTags.AVAILABILITY),
            )
            OutlinedButton(
                onClick = viewModel::checkAvailability,
                modifier = Modifier
                    .padding(top = 8.dp)
                    .testTag(WorkTags.CHECK_AVAILABILITY),
            ) {
                Text(stringResource(R.string.work_check_availability))
            }
        }

        Button(
            onClick = { onFindBook(viewModel.title) },
            modifier = Modifier
                .padding(top = 8.dp)
                .fillMaxWidth()
                .testTag(WorkTags.FIND_AUDIOBOOK),
        ) {
            Text(stringResource(R.string.work_find_audiobook))
        }

        // Explicit availability tracking (design 5.4): the bounded scanner
        // recheck surfaces a deduplicated update when a recording appears.
        OutlinedButton(
            onClick = viewModel::toggleTrack,
            modifier = Modifier
                .padding(top = 8.dp)
                .fillMaxWidth()
                .testTag(WorkTags.TRACK),
        ) {
            Text(
                stringResource(
                    if (state.tracked) R.string.work_untrack else R.string.work_track,
                ),
            )
        }
    }
}

private fun providerLabel(provider: String): String = when (provider) {
    org.readaloud.app.domain.model.MetadataWork.PROVIDER_OPEN_LIBRARY -> "Open Library"
    else -> provider
}