// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.mybooks

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import org.readaloud.app.R
import org.readaloud.app.data.imports.LibraryFileFormat
import org.readaloud.app.util.catching

@Composable
internal fun AmazonImportGuide(
    format: LibraryFileFormat,
    pending: Boolean,
    onPendingChange: (Boolean) -> Unit,
    onChoose: () -> Unit,
) {
    val browser = LocalUriHandler.current
    var expanded by rememberSaveable(format) { mutableStateOf(false) }
    var linkFailed by rememberSaveable(format) { mutableStateOf(false) }
    val kindle = format == LibraryFileFormat.KINDLE
    fun open(url: String) {
        linkFailed = catching { browser.openUri(url) }.isFailure
    }
    Column {
        TextButton(
            onClick = { expanded = !expanded },
            modifier = Modifier.testTag("importBooks.guide.${format.name}"),
        ) {
            Text(stringResource(if (kindle) R.string.import_amazon_kindle_title else R.string.import_amazon_audible_title))
        }
        if (pending) {
            Text(stringResource(R.string.import_amazon_pending))
            TextButton(onClick = { onPendingChange(false) }, modifier = Modifier.testTag("importBooks.dismiss.${format.name}")) {
                Text(stringResource(R.string.import_amazon_dismiss))
            }
        }
        if (expanded) {
            Text(stringResource(if (kindle) R.string.import_amazon_kindle_text else R.string.import_amazon_audible_text))
            TextButton(onClick = { open("https://www.amazon.co.uk/hz/privacy-central/data-requests/preview.html") }) {
                Text(stringResource(R.string.import_amazon_request_uk))
            }
            TextButton(onClick = {
                open(if (kindle) "https://www.amazon.co.uk/gp/help/customer/search?query=Request+My+Data"
                else "https://help.audible.com/s/article/manage-your-personal-data?language=en_GB")
            }) {
                Text(stringResource(R.string.import_amazon_help))
            }
            if (!pending) {
                TextButton(onClick = { onPendingChange(true) }, modifier = Modifier.testTag("importBooks.requested.${format.name}")) {
                    Text(stringResource(R.string.import_amazon_requested))
                }
            }
        }
        if (pending || expanded) {
            OutlinedButton(onClick = onChoose, modifier = Modifier.testTag("importBooks.chooseZip.${format.name}")) {
                Text(stringResource(R.string.import_amazon_choose_zip))
            }
        }
        if (linkFailed) Text(stringResource(R.string.import_read_failed))
    }
}
