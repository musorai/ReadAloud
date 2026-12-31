// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.mybooks

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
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
import org.readaloud.app.data.imports.LibraryConsentState
import org.readaloud.app.data.imports.LibraryScanInfo
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.ui.screens.search.sourceLabelRes

@Composable
internal fun LibraryScanControls(info: LibraryScanInfo, manageSources: () -> Unit, model: MyBooksViewModel) {
    var shown by remember(info.eligible) { mutableStateOf(false) }
    var revoke by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(when (info.state) {
            null -> R.string.my_books_scan_off
            LibraryConsentState.ACTIVE -> R.string.my_books_scan_active
            LibraryConsentState.PAUSED -> R.string.my_books_scan_paused
            LibraryConsentState.REVOKED -> R.string.my_books_scan_revoked
        }), modifier = Modifier.testTag("myBooks.scan.status"))
        if (info.total > 0 && info.state != LibraryConsentState.REVOKED) {
            Text(stringResource(R.string.my_books_scan_progress, info.checked, info.total))
        }
        info.lastScan?.let { Text(stringResource(R.string.my_books_scan_last, libraryDate(it))) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            when (info.state) {
                LibraryConsentState.ACTIVE -> {
                    TextButton(onClick = model::pauseScan) { Text(stringResource(R.string.my_books_scan_pause)) }
                    TextButton(onClick = model::retryScan) { Text(stringResource(R.string.my_books_scan_check)) }
                }
                LibraryConsentState.PAUSED -> {
                    TextButton(onClick = model::resumeScan) { Text(stringResource(R.string.my_books_scan_resume)) }
                }
                else -> Unit
            }
            TextButton(onClick = { shown = true }, modifier = Modifier.testTag("myBooks.scan.open")) {
                Text(stringResource(if (info.state == LibraryConsentState.ACTIVE || info.state == LibraryConsentState.PAUSED)
                    R.string.my_books_scan_change else R.string.my_books_scan_open))
            }
            if (info.state == LibraryConsentState.ACTIVE || info.state == LibraryConsentState.PAUSED) {
                TextButton(onClick = { revoke = true }) { Text(stringResource(R.string.my_books_scan_stop)) }
            }
        }
    }
    if (shown) {
        LibraryScanConsent(
            info.eligible, dismiss = { shown = false },
            manageSources = { shown = false; manageSources() },
            approve = { recipients, wifiOnly ->
                shown = false
                model.approveScan(recipients, info.eligible, wifiOnly)
            },
        )
    }
    if (revoke) {
        AlertDialog(
            onDismissRequest = { revoke = false },
            title = { Text(stringResource(R.string.my_books_scan_stop)) },
            text = { Text(stringResource(R.string.my_books_scan_stop_explain)) },
            confirmButton = {
                Button(onClick = { revoke = false; model.revokeScan() }) { Text(stringResource(R.string.my_books_scan_stop)) }
            },
            dismissButton = {
                TextButton(onClick = { revoke = false }) { Text(stringResource(R.string.common_cancel)) }
            },
        )
    }
}

@Composable
private fun LibraryScanConsent(
    eligible: List<BookSource>,
    dismiss: () -> Unit,
    manageSources: () -> Unit,
    approve: (Set<BookSource>, Boolean) -> Unit,
) {
    var selected by remember(eligible) { mutableStateOf(emptySet<BookSource>()) }
    var wifiOnly by remember { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.my_books_scan_pending)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.my_books_scan_explain))
                eligible.forEach { source ->
                    val checked = source in selected
                    Row(Modifier.toggleable(checked, role = Role.Checkbox, onValueChange = { enable ->
                        selected = if (enable) selected + source else selected - source
                    }).testTag("myBooks.scan.source.${source.name}"), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = checked, onCheckedChange = null)
                        Text(stringResource(sourceLabelRes(source)))
                    }
                }
                Row(Modifier.toggleable(wifiOnly, role = Role.Checkbox, onValueChange = { wifiOnly = it }),
                    verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = wifiOnly, onCheckedChange = null)
                    Text(stringResource(R.string.my_books_scan_wifi))
                }
                TextButton(onClick = manageSources) { Text(stringResource(R.string.discover_manage_sources)) }
            }
        },
        confirmButton = {
            Button(
                onClick = { approve(selected, wifiOnly) },
                enabled = selected.isNotEmpty(),
                modifier = Modifier.testTag("myBooks.scan.allow"),
            ) { Text(stringResource(R.string.my_books_scan_allow)) }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}
