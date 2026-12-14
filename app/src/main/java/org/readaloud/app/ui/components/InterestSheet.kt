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
 * Static genre-id → label-resource map. Deliberately NOT resolved through
 * `Resources.getIdentifier` by a constructed name: release builds shrink
 * resources and would strip the dynamically-referenced `genre_*` strings
 * (caught by the 0.8.0 pre-publish smoke — the sheet showed raw IDs). A
 * static map is R8/resource-shrinker visible and unit-checkable.
 */
internal val GENRE_LABEL_RES: Map<String, Int> = mapOf(
    "fantasy_scifi" to R.string.genre_fantasy_scifi,
    "detective_thriller" to R.string.genre_detective_thriller,
    "fiction_prose" to R.string.genre_fiction_prose,
    "horror_mystery" to R.string.genre_horror_mystery,
    "classics" to R.string.genre_classics,
    "history" to R.string.genre_history,
    "adventure" to R.string.genre_adventure,
    "science_nonfiction" to R.string.genre_science_nonfiction,
    "biography" to R.string.genre_biography,
    "psychology_philosophy" to R.string.genre_psychology_philosophy,
    "poetry" to R.string.genre_poetry,
    "children" to R.string.genre_children,
    "romance" to R.string.genre_romance,
    "drama_comedy" to R.string.genre_drama_comedy,
    "humor" to R.string.genre_humor,
    "religion" to R.string.genre_religion,
    "business" to R.string.genre_business,
)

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
        GENRE_LABEL_RES[genreId]?.let { context.getString(it) } ?: genreId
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
