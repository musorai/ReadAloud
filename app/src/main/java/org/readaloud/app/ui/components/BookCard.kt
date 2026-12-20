package org.readaloud.app.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
 *
 * [onRemove] (continue-listing removal design 2.1) adds two removal entry
 * points, wired ONLY for the Continue Listening lane: a dismiss (X) button
 * overlaid on the cover, and a long-press menu with "Remove from Continue
 * Listening" - the accessible path next to the X (the Library rows carry the
 * swipe fast path plus the same menu).
 */
@Composable
fun BookCard(
    item: ShelfItem,
    onClick: () -> Unit,
    onResume: (() -> Unit)? = null,
    onSkip: (() -> Unit)? = null,
    skipLabelRes: Int = R.string.home_skip_series,
    onRemove: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    feedback: (@Composable () -> Unit)? = null,
    testTag: String? = null,
) {
    // The external-card variant never renders through BookCard (the lane
    // branches before), so a ShelfItem here always carries its Book.
    val book = requireNotNull(item.book) {
        "BookCard requires a Book item; external listings render via the lane branch"
    }
    var removeMenuVisible by remember { mutableStateOf(false) }
    val removeLabel = stringResource(R.string.home_remove_from_continue)
    Card(modifier = modifier.width(160.dp)) {
        Column(
            modifier = Modifier
                .then(
                    if (onRemove != null) {
                        Modifier.combinedClickable(
                            onClick = onClick,
                            onLongClick = { removeMenuVisible = true },
                        )
                    } else {
                        Modifier.clickable(onClick = onClick)
                    },
                )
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
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = book.title,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        feedback?.invoke()
                        // Dismiss (X): continue-listing removal design 2.1.
                        // Lives beside the title (the card's labeled-action
                        // shape) - an overlay on the cover broke the card's
                        // measurement in the lane's LazyRow context.
                        if (onRemove != null) {
                            IconButton(
                                onClick = onRemove,
                                modifier = Modifier.testTag(
                                    if (testTag != null) "$testTag.dismiss" else "bookCard.dismiss",
                                ),
                            ) {
                                Icon(
                                    Icons.Filled.Close,
                                    contentDescription = removeLabel,
                                )
                            }
                        }
                    }
                    Text(
                        text = book.author,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val access = item.access ?: org.readaloud.app.domain.model.DiscoveryAccess.classify(
                        book, org.readaloud.app.domain.model.DiscoveryAccess.Inputs(),
                    ).kind
                    Text(stringResource(when (access) {
                        org.readaloud.app.domain.model.AccessKind.FULL -> R.string.profile_reason_access
                        org.readaloud.app.domain.model.AccessKind.PREVIEW -> R.string.card_preview
                        org.readaloud.app.domain.model.AccessKind.UNAVAILABLE -> R.string.card_unavailable
                        org.readaloud.app.domain.model.AccessKind.UNKNOWN -> R.string.card_check
                    }), style = MaterialTheme.typography.labelSmall)
                    SeriesLink(book)
                    if (item.reasonLabelRes == R.string.popular_measure_listeners) {
                        book.listenersCount?.takeIf { it > 0 }?.let {
                            Text("%,d".format(it) + " " + stringResource(R.string.detail_listeners),
                                style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    book.rating?.let { score ->
                        PublishedRating(
                            rating = org.readaloud.app.domain.model.AttributedRating(
                                provider = stringResource(org.readaloud.app.ui.screens.search.sourceLabelRes(book.source)),
                                score = score, scale = 5.0, voteCount = book.ratingCount,
                                scope = org.readaloud.app.domain.model.RatingScope.RECORDING,
                            ),
                            narrator = book.narrator,
                        )
                    }
                    item.reasonLabelRes?.takeUnless {
                        it == R.string.profile_reason_access && access == org.readaloud.app.domain.model.AccessKind.FULL
                    }?.let { reasonRes ->
                        Text(
                            text = stringResource(reasonRes),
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
                    // Long-press menu (continue-listing removal design 2.1):
                    // the accessible removal path next to the X overlay;
                    // TalkBack exposes long-press.
                    if (onRemove != null) {
                        DropdownMenu(
                            expanded = removeMenuVisible,
                            onDismissRequest = { removeMenuVisible = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text(removeLabel) },
                                modifier = Modifier.testTag(
                                    if (testTag != null) "$testTag.removeMenu" else "bookCard.removeMenu",
                                ),
                                onClick = {
                                    removeMenuVisible = false
                                    onRemove()
                                },
                            )
                        }
                    }
                }
            }
        }
}
