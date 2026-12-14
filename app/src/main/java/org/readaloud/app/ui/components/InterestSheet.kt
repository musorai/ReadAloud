package org.readaloud.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.readaloud.app.R
import org.readaloud.app.domain.model.DiscoveryGenres

/** Test tags for the shared interests sheet (screen.control convention). */
object InterestSheetTags {
    const val SHEET = "home.interestSheet"
    const val CHIP = "home.interestChip"
    const val SAVE = "home.interestSave"
    const val SKIP = "home.interestSkip"
}

/**
 * The canonical-genre interests sheet (discovery design section 1), shared by
 * the Home invitation and the Settings editor. The draft is sheet-local:
 * toggles live here and DISCARD on outside dismissal; only Save persists.
 * [showSkip] renders the first-setup Skip action (Home invitation); the
 * Settings editor hides it — closing without Save simply discards.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InterestSheet(
    selected: List<String>,
    onSave: (List<String>) -> Unit,
    onDismiss: () -> Unit,
    onSkip: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val labelOf: (String) -> String = { genreId ->
        val res = context.resources.getIdentifier(
            DiscoveryGenres.labelKey(genreId),
            "string",
            context.packageName,
        )
        if (res != 0) context.getString(res) else genreId
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(InterestSheetTags.SHEET),
    ) {
        // The draft is sheet-local: toggles live here and DISCARD on outside
        // dismissal; only Save persists (design section 1).
        var draft by remember { mutableStateOf(selected) }
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Text(
                text = stringResource(R.string.interests_title),
                style = MaterialTheme.typography.titleMedium,
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            ) {
                DiscoveryGenres.ALL.forEach { genre ->
                    val selectedNow = genre.id in draft
                    FilterChip(
                        selected = selectedNow,
                        onClick = {
                            draft = if (selectedNow) draft - genre.id else draft + genre.id
                        },
                        label = { Text(labelOf(genre.id)) },
                        modifier = Modifier
                            .padding(end = 8.dp)
                            .testTag(InterestSheetTags.CHIP + ".${genre.id}"),
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = { onSave(draft) },
                    modifier = Modifier.testTag(InterestSheetTags.SAVE),
                ) {
                    Text(stringResource(R.string.interests_save))
                }
                if (onSkip != null) {
                    TextButton(
                        onClick = onSkip,
                        modifier = Modifier.testTag(InterestSheetTags.SKIP),
                    ) {
                        Text(stringResource(R.string.interests_skip))
                    }
                }
            }
        }
    }
}
