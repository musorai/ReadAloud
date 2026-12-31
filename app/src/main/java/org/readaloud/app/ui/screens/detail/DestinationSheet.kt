// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.detail

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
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
import org.readaloud.app.R
import org.readaloud.app.domain.model.DownloadDestination

object DestinationSheetTags {
    const val SHEET = "detail.destinationSheet"
    const val OPTION = "detail.destination"
    const val REMEMBER = "detail.rememberDestination"
}

/**
 * Per-download destination chooser (Phase 9). Modal per Material 3: scrim tap or
 * swipe dismisses and the download does not proceed. Option subtext makes the
 * outcome explicit so "Copy to server" and "Both" cannot be misread.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DestinationSheet(
    onPicked: (DownloadDestination, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var remember by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(modifier = Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
            Text(
                text = stringResource(R.string.detail_destination_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            Option(
                destination = DownloadDestination.DEVICE,
                titleRes = R.string.detail_dest_device,
                subRes = R.string.detail_dest_device_sub,
                onPicked = onPicked,
                remember = remember,
            )
            Option(
                destination = DownloadDestination.SERVER,
                titleRes = R.string.detail_dest_server,
                subRes = R.string.detail_dest_server_sub,
                onPicked = onPicked,
                remember = remember,
            )
            Option(
                destination = DownloadDestination.BOTH,
                titleRes = R.string.detail_dest_both,
                subRes = R.string.detail_dest_both_sub,
                onPicked = onPicked,
                remember = remember,
            )
            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            ) {
                Checkbox(
                    checked = remember,
                    onCheckedChange = { remember = it },
                    modifier = Modifier.testTag(DestinationSheetTags.REMEMBER),
                )
                Text(stringResource(R.string.detail_remember_choice))
            }
        }
    }
}

@Composable
private fun Option(
    destination: DownloadDestination,
    titleRes: Int,
    subRes: Int,
    onPicked: (DownloadDestination, Boolean) -> Unit,
    remember: Boolean,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onPicked(destination, remember) }
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .testTag("${DestinationSheetTags.OPTION}.${destination.name}"),
    ) {
        Text(stringResource(titleRes), style = MaterialTheme.typography.bodyLarge)
        Text(
            stringResource(subRes),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}