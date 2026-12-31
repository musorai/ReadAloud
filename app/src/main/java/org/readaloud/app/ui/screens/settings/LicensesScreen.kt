// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.settings

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.readaloud.app.R

/** Offline legal notices; every body is loaded from this APK's license assets. */
object LicensesTags {
    const val SCREEN = "licenses.screen"
    const val INTRO = "licenses.intro"
    const val AGPL = "licenses.agpl"
    const val GPL = "licenses.gpl"
    const val THIRD_PARTY = "licenses.thirdParty"
    const val APACHE = "licenses.apache"
    const val OFL = "licenses.ofl"
}

private const val GPL_MODULE_INVENTORY =
    "Lirelle selective ports — GPL-3.0-or-later; PLANNED / NOT BUNDLED in this release.\n" +
        "Lirelle JavaScript modules selected for later ports: " +
        "reader.js, formats.js, selection.js, find.js, marks.js.\n" +
        "Lirelle Kotlin ported files: none in this release.\n" +
        "Absorb Kotlin ported files: none in this release; media-overlay, sleep and policy " +
        "slices are planned / not bundled.\n" +
        "Absorb copyright: Nathan Poulson and per-file upstream co-authors.\n\n"

private data class OfflineLicenses(
    val agpl: String,
    val gpl: String,
    val thirdParty: String,
    val apache: String,
    val ofl: String,
)

@Composable
fun LicensesScreen() {
    val context = LocalContext.current
    val licenses = remember(context) { loadOfflineLicenses(context) }
    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag(LicensesTags.SCREEN),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item { Text(stringResource(R.string.ui_licenses), style = MaterialTheme.typography.titleLarge) }
        item {
            Text(
                text = stringResource(R.string.ux_licenses_copyright_notices_open_source_software_bundled),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag(LicensesTags.INTRO),
            )
        }
        item {
            LicenseAccordion(
                tag = LicensesTags.AGPL,
                title = "ReadAloud original source — AGPL-3.0-only",
                body = "Copyright (c) 2026 Yury Yudin\n\n${licenses.agpl}",
            )
        }
        item {
            LicenseAccordion(
                tag = LicensesTags.GPL,
                title = "Lirelle / Absorb — GPL-3.0-or-later",
                body = GPL_MODULE_INVENTORY + licenses.gpl,
            )
        }
        item {
            LicenseAccordion(
                tag = LicensesTags.THIRD_PARTY,
                title = "foliate-js / fflate / zip.js — MIT / BSD-3-Clause",
                body = licenses.thirdParty,
            )
        }
        item {
            LicenseAccordion(
                tag = LicensesTags.APACHE,
                title = "PdfiumAndroidKt / PDFium — Apache-2.0 / BSD-3-Clause (not bundled)",
                body = licenses.apache,
            )
        }
        item {
            LicenseAccordion(
                tag = LicensesTags.OFL,
                title = "Fonts — OFL-1.1 (not bundled)",
                body = licenses.ofl,
            )
        }
    }
}

@Composable
private fun LicenseAccordion(tag: String, title: String, body: String) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .testTag(tag)
                .padding(vertical = 12.dp),
        ) {
            Text(text = title, style = MaterialTheme.typography.titleMedium)
        }
        if (expanded) {
            Text(
                text = body,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.fillMaxWidth().testTag("$tag.fullText"),
            )
        }
        HorizontalDivider()
    }
}

private fun loadOfflineLicenses(context: Context): OfflineLicenses {
    val notices = readLicenseAsset(context, "THIRD_PARTY_NOTICES.txt")
    val absorbPermission = notices.section(
        "PLANNED / NOT BUNDLED: Absorb additional permission under GPL section 7",
        "PLANNED / NOT BUNDLED: io.legere:pdfiumandroid",
    )
    return OfflineLicenses(
        agpl = readLicenseAsset(context, "AGPL-3.0.txt"),
        gpl = readLicenseAsset(context, "GPL-3.0.txt") + "\n\n" + absorbPermission,
        thirdParty = notices.section("BUNDLED: foliate-js", "READALOUD ORIGINAL SOURCE"),
        apache = notices.section(
            "PLANNED / NOT BUNDLED: io.legere:pdfiumandroid",
            "PLANNED / NOT BUNDLED: Fonts",
        ),
        ofl = notices.section("PLANNED / NOT BUNDLED: Fonts"),
    )
}

private fun readLicenseAsset(context: Context, name: String): String =
    context.assets.open("licenses/$name").bufferedReader().use { it.readText() }

private fun String.section(startMarker: String, endMarker: String? = null): String {
    val start = indexOf(startMarker)
    require(start >= 0) { "Missing license notice: $startMarker" }
    val end = endMarker?.let { marker ->
        indexOf(marker, startIndex = start + startMarker.length).also {
            require(it >= 0) { "Missing license notice boundary: $marker" }
        }
    } ?: length
    return substring(start, end).trim()
}
