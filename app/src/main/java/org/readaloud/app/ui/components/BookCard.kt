package org.readaloud.app.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.readaloud.app.R
import org.readaloud.app.domain.model.ShelfItem

/**
 * The single cover-first book card shared by every Home shelf, personal and
 * public alike (product doc section 3.3). Same cover frame, dimensions, and
 * title/author placement across all lanes; optional decorations (progress, an
 * explicit resume action, a recommendation reason, a series label) are additive
 * and never change the base card size.
 *
 * Progress uses the book-relative playback model; an unknown progress renders no
 * bar rather than a fabricated 0%. Missing artwork uses the designed placeholder
 * via [BookCover].
 */
@Composable
fun BookCard(
    item: ShelfItem,
    onClick: () -> Unit,
    onResume: (() -> Unit)? = null,
    onSkip: (() -> Unit)? = null,
    skipLabelRes: Int = R.string.home_skip_series,
    modifier: Modifier = Modifier,
    testTag: String? = null,
) {
    val book = item.book
    Card(modifier = modifier.width(160.dp)) {
        Column(
            modifier = Modifier
                .clickable(onClick = onClick)
                .then(if (testTag != null) Modifier.testTag(testTag) else Modifier),
        ) {
            Box {
                BookCover(
                    coverUrl = book.coverUrl,
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(2f / 3f),
                )
                val progress = item.progressFraction
                if (progress != null) {
                    LinearProgressIndicator(
                        progress = { progress.coerceIn(0f, 1f) },
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth(),
                    )
                }
            }
            Column(
                modifier = Modifier.padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = book.title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = book.author,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                item.reasonLabel?.let { reason ->
                    Text(
                        text = reason,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                item.seriesLabel?.let { label ->
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (onResume != null) {
                    TextButton(
                        onClick = onResume,
                        modifier = Modifier.testTag(
                            if (testTag != null) "$testTag.resume" else "bookCard.resume",
                        ),
                    ) {
                        Text(text = stringResource(R.string.home_resume))
                    }
                }
                // Phase 13: explicit, reversible skip for the series lane.
                if (onSkip != null) {
                    TextButton(
                        onClick = onSkip,
                        modifier = Modifier.testTag(
                            if (testTag != null) "$testTag.skip" else "bookCard.skip",
                        ),
                    ) {
                        Text(text = stringResource(skipLabelRes))
                    }
                }
            }
        }
    }
}