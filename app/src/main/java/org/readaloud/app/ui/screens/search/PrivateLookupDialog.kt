// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.search

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import org.readaloud.app.R
import org.readaloud.app.domain.model.BookSource

@Composable
internal fun PrivateLookupDialog(
    title: String,
    available: List<BookSource>,
    onDismiss: () -> Unit,
    onManageSources: () -> Unit,
    onApprove: (Set<BookSource>) -> Unit,
) {
    var selected by remember(available) { mutableStateOf(emptySet<BookSource>()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.private_lookup_open)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.private_lookup_explain, title))
                if (available.isEmpty()) {
                    TextButton(onClick = onManageSources) {
                        Text(stringResource(R.string.discover_manage_sources))
                    }
                }
                available.forEach { source ->
                    val checked = source in selected
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .toggleable(
                                value = checked,
                                role = Role.Checkbox,
                                onValueChange = { selected = if (it) selected + source else selected - source },
                            )
                            .testTag("${SearchTags.PRIVATE_LOOKUP_RECIPIENT}.${source.name}"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = checked, onCheckedChange = null)
                        Text(stringResource(sourceLabelRes(source)), Modifier.padding(start = 8.dp))
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = selected.isNotEmpty(),
                onClick = { onApprove(selected) },
                modifier = Modifier.testTag(SearchTags.PRIVATE_LOOKUP_APPROVE),
            ) {
                Text(stringResource(R.string.private_lookup_approve))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag(SearchTags.PRIVATE_LOOKUP_CANCEL),
            ) {
                Text(stringResource(R.string.common_cancel))
            }
        },
    )
}
