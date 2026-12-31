// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.readaloud.app.R
import org.readaloud.app.domain.model.AccessKind
import org.readaloud.app.domain.model.AttributedRating
import org.readaloud.app.domain.model.DiscoveryAccess
import org.readaloud.app.domain.model.RatingScope
import org.readaloud.app.domain.model.ShelfItem
import org.readaloud.app.ui.screens.search.sourceLabelRes

/** One cover-first layout for both recordings and external listings. */
@Composable
internal fun BookCard(
    item: ShelfItem,
    testTag: String,
    onClick: () -> Unit,
    remainingMs: Long?,
    onResume: (() -> Unit)?,
    onRemove: (() -> Unit)?,
    actions: @Composable () -> Unit,
) {
    val book = item.book
    val listing = item.externalListing
    val title = book?.title ?: requireNotNull(listing).title
    val rating = listing?.rating ?: book?.rating?.let { score ->
        AttributedRating(
            provider = stringResource(sourceLabelRes(book.source)),
            score = score, scale = 5.0, voteCount = book.ratingCount, scope = RatingScope.RECORDING,
        )
    }
    var removeMenu by remember(testTag) { mutableStateOf(false) }
    val removeLabel = stringResource(R.string.home_remove_from_continue)
    // Let the badge, byline and actions grow with accessibility text.
    val width = 144.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.5f)
    Column(
        Modifier.width(width).testTag(testTag).then(
            if (onRemove == null) Modifier.clickable(onClick = onClick)
            else Modifier.combinedClickable(
                onClick = onClick, onLongClickLabel = removeLabel, onLongClick = { removeMenu = true },
            ),
        ),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(12.dp))) {
            BookCover(book?.coverUrl ?: listing?.coverUrl, Modifier.matchParentSize())
            Box(Modifier.align(Alignment.TopEnd)) {
                if (onRemove != null) {
                    CoverAction(Icons.Default.Close, removeLabel, "$testTag.dismiss", onRemove)
                    DropdownMenu(removeMenu, { removeMenu = false }) {
                        DropdownMenuItem(
                            text = { Text(removeLabel) }, modifier = Modifier.testTag("$testTag.removeMenu"),
                            onClick = { removeMenu = false; onRemove() },
                        )
                    }
                } else actions()
            }
            if (onResume != null) {
                item.progressFraction?.let { progress ->
                    LinearProgressIndicator(
                        progress = { progress.coerceIn(0f, 1f) },
                        modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
                    )
                }
            } else if (rating != null) {
                PublishedRating(rating, book?.narrator ?: listing?.narrator,
                    Modifier.align(Alignment.BottomEnd).padding(horizontal = 6.dp), badge = true)
            }
        }
        Text(
            title, style = MaterialTheme.typography.titleSmall,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 8.dp),
        )
        Text(
            book?.author ?: listing?.author.orEmpty(), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        if (onResume != null) {
            // Show available rating in caption as well on Continue shelves where
            // the cover badge is used for playback progress.
            CompactPublishedRating(rating = rating, modifier = Modifier.padding(top = 4.dp))
            remainingMs?.takeIf { it > 0 }?.let {
                val minutes = (it - 1) / 60_000 + 1
                Text(
                    if (minutes >= 60) stringResource(R.string.home_hours_left, minutes / 60, minutes % 60)
                    else stringResource(R.string.home_minutes_left, minutes),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            FilledTonalButton(
                onClick = onResume, modifier = Modifier.fillMaxWidth().testTag("$testTag.resume"),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.home_resume))
            }
        } else {
            CardCaption(item)
        }
    }
}

@Composable
private fun CardCaption(item: ShelfItem) {
    val book = item.book
    val access = item.access ?: book?.let { DiscoveryAccess.classify(it, DiscoveryAccess.Inputs()).kind }
    val label = when {
        access == AccessKind.PREVIEW -> R.string.card_preview
        access == AccessKind.UNAVAILABLE -> R.string.card_unavailable
        access == AccessKind.FULL && item.missingSeriesVolume == null -> R.string.home_available
        else -> null
    }
    val caption = label?.let { stringResource(it) } ?: item.externalListing?.provider?.displayName
    if (caption != null) {
        Text(
            caption, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.padding(top = 5.dp).background(MaterialTheme.colorScheme.secondaryContainer, CircleShape)
                .padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
    val reason = when (val reason = item.reasonLabelRes) {
        R.string.popular_measure_listeners -> book?.listenersCount?.takeIf { it > 0 }?.let {
            "%,d".format(it) + " " + stringResource(R.string.detail_listeners)
        }
        R.string.series_fill_gap -> item.missingSeriesVolume?.let { stringResource(R.string.series_fill_specific_gap, it) }
        null, R.string.popular_measure_audible_best -> when {
            item.possibleCopy -> stringResource(R.string.card_possible_copy)
            item.seriesLabel != null -> listOfNotNull(
                item.seriesLabel, book?.seriesPosition?.takeIf { it.isNotBlank() },
            ).joinToString(" · ")
            else -> null
        }
        R.string.profile_reason_access -> null
        else -> stringResource(reason)
    }
    if (reason != null) Text(
        reason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 4.dp), maxLines = 2, overflow = TextOverflow.Ellipsis,
    )
}

/** Small visible control with a full touch target against arbitrary artwork. */
@Composable
internal fun CoverAction(icon: ImageVector, label: String, tag: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.testTag(tag)) {
        Icon(icon, label, tint = Color.White, modifier = Modifier.size(30.dp)
            .background(Color.Black.copy(alpha = 0.72f), CircleShape).padding(5.dp))
    }
}
