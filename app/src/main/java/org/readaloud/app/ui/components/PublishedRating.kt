// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.math.RoundingMode
import java.text.NumberFormat
import java.util.Locale
import org.readaloud.app.R
import org.readaloud.app.domain.model.AttributedRating
import org.readaloud.app.domain.model.RatingScope
import org.readaloud.app.domain.model.ResolvedCardRating
import org.readaloud.app.domain.model.displayScore
import org.readaloud.app.domain.model.isPublished

/** Opens the published evidence independently of the enclosing book card. */
@Composable
internal fun PublishedRating(
    rating: AttributedRating,
    narrator: String? = null,
    modifier: Modifier = Modifier,
    detailed: Boolean = false,
    badge: Boolean = false,
) {
    if (!rating.isPublished()) return
    var expanded by rememberSaveable { mutableStateOf(false) }
    val label = stringResource(R.string.discover_rating_details)
    val locale = LocalConfiguration.current.locales[0]
    val summary = if (badge) {
        val score = stringResource(R.string.chart_score, rating.displayScore(), rating.scale, rating.provider)
        val votes = rating.voteCount?.let { stringResource(R.string.chart_votes, it) }
        listOfNotNull(score, votes).joinToString(", ")
    } else null
    Column(
        modifier.then(if (summary != null) Modifier.semantics { contentDescription = summary } else Modifier)
            .clickable(onClickLabel = label) { expanded = true }.heightIn(min = 48.dp),
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
    ) {
        if (detailed) {
            Text(stringResource(R.string.chart_score, rating.displayScore(), rating.scale, rating.provider),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            rating.voteCount?.let { Text(stringResource(R.string.chart_votes, it), style = MaterialTheme.typography.bodySmall) }
        } else Text(
            text = buildString {
                append("★ ")
                append(java.text.NumberFormat.getNumberInstance(locale).apply {
                    minimumFractionDigits = 1
                    maximumFractionDigits = 2
                }.format(rating.displayScore()))
                rating.voteCount?.let { count ->
                    append(" · ")
                    if (badge && count >= 100_000) {
                        append(android.icu.text.CompactDecimalFormat.getInstance(
                            locale, android.icu.text.CompactDecimalFormat.CompactStyle.SHORT,
                        ).apply { maximumSignificantDigits = 3 }.format(count.toLong()))
                    } else append("%,d".format(locale, count))
                }
            },
            style = MaterialTheme.typography.labelMedium,
            color = if (badge) Color.White else MaterialTheme.colorScheme.primary,
            modifier = if (badge) Modifier.background(Color.Black.copy(alpha = 0.78f), CircleShape)
                .padding(horizontal = 8.dp, vertical = 3.dp) else Modifier,
        )
        if (!badge && rating.scope == RatingScope.WORK) {
            Text(stringResource(R.string.rating_work_scope), style = MaterialTheme.typography.labelSmall)
        }
    }
    if (expanded) AlertDialog(
        onDismissRequest = { expanded = false },
        title = { Text(stringResource(R.string.discovery_book_ratings)) },
        text = {
            Column {
                Text(stringResource(R.string.chart_score, rating.displayScore(), rating.scale, rating.provider))
                rating.voteCount?.let { Text(stringResource(R.string.chart_votes, it)) }
                Text(stringResource(if (rating.scope == RatingScope.RECORDING) R.string.rating_recording_scope
                    else R.string.rating_work_scope))
                narrator?.takeIf { rating.scope == RatingScope.RECORDING && it.isNotBlank() }?.let {
                    Text(stringResource(R.string.discovery_book_narrated_by, it))
                }
            }
        },
        confirmButton = { TextButton(onClick = { expanded = false }) { Text(stringResource(R.string.common_ok)) } },
    )
}

/** Compact vote count for cards, with one decimal below 10k and above 1M. */
internal fun compactVotesLabel(count: Long?, locale: Locale): String? {
    if (count == null || count <= 0L) return null
    return when {
        count < 1_000L -> NumberFormat.getIntegerInstance(locale).format(count)
        count < 10_000L -> NumberFormat.getNumberInstance(locale).apply {
            minimumFractionDigits = 0
            maximumFractionDigits = 1
        }.format(count / 1_000.0) + "k"
        count < 1_000_000L -> (count / 1_000.0).toBigDecimal()
            .setScale(0, RoundingMode.HALF_UP).toInt().coerceAtMost(999).toString() + "k"
        else -> NumberFormat.getNumberInstance(locale).apply {
            minimumFractionDigits = 0
            maximumFractionDigits = 1
        }.format(count / 1_000_000.0) + "M"
    }
}

internal fun compactVotesLabel(count: Int?, locale: Locale): String? =
    compactVotesLabel(count?.toLong(), locale)

/** Number-only card metric, optionally followed by its compact vote count. */
internal fun cardRatingLabel(rating: AttributedRating, locale: Locale): String? {
    if (!rating.isPublished()) return null
    val score = NumberFormat.getNumberInstance(locale).apply {
        minimumFractionDigits = 1
        maximumFractionDigits = 2
    }.format(rating.displayScore())
    val votes = compactVotesLabel(rating.voteCount?.toLong(), locale)
    return score + (votes?.let { " ($it)" } ?: "")
}

/** Row metric retains exact votes and makes a non-five-point scale explicit. */
internal fun rowRatingLabel(rating: AttributedRating, locale: Locale): String? {
    if (!rating.isPublished()) return null
    if (rating.scale == 5.0) return compactRatingLabel(rating, locale)
    val score = NumberFormat.getNumberInstance(locale).apply {
        minimumFractionDigits = 1
        maximumFractionDigits = 2
    }.format(rating.displayScore())
    val votes = rating.voteCount?.takeIf { it > 0 }?.let {
        NumberFormat.getIntegerInstance(locale).format(it)
    }
    return "★ $score / ${rating.scale.toInt()}" + (votes?.let { " · $it" } ?: "")
}

/**
 * Pure display label for an available published rating, independent of which
 * list the book appears in. Low vote counts never suppress display (the 20-vote
 * rule applies only to Top rated eligibility/ranking, never to showing a rating).
 * Returns null for unrated placeholders (score 0 or out-of-scale values).
 */
internal fun compactRatingLabel(rating: AttributedRating, locale: Locale): String? {
    if (!rating.isPublished()) return null
    val score = java.text.NumberFormat.getNumberInstance(locale).apply {
        minimumFractionDigits = 1
        maximumFractionDigits = 2
    }.format(rating.displayScore())
    val votes = rating.voteCount?.takeIf { it > 0 }?.let {
        java.text.NumberFormat.getIntegerInstance(locale).format(it)
    }
    return "★ $score" + (votes?.let { " · $it" } ?: "")
}

/**
 * Compact, non-clickable inline rating for rows and cards. Safe inside clickable
 * list rows (no nested dialog or 48dp touch-target minimum). Renders nothing
 * unless a real published rating exists on the item.
 */
@Composable
internal fun CompactPublishedRating(
    rating: AttributedRating?,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = 10.5.sp,
) {
    val locale = LocalConfiguration.current.locales[0]
    val label = rating?.let { compactRatingLabel(it, locale) } ?: return
    val style = MaterialTheme.typography.labelSmall.copy(
        fontSize = fontSize,
        fontWeight = FontWeight.Medium,
        color = MaterialTheme.colorScheme.primary,
    )
    androidx.compose.material3.Text(
        text = label,
        style = style,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

/** Fixed-height card rating slot shared by native and combined ratings. */
@Composable
internal fun PublishedCardRatingSlot(
    rating: AttributedRating?,
    workTagText: String?,
    contributorLabels: List<String>,
    unratedFallbackText: String? = null,
    modifier: Modifier = Modifier,
) {
    val locale = LocalConfiguration.current.locales[0]
    val label = rating?.let { cardRatingLabel(it, locale) }
    val accessibilityLabel = if (rating != null && label != null) {
        stringResource(
            if (rating.scope == RatingScope.WORK) R.string.rating_work_scope
            else R.string.rating_recording_scope,
        ) + " " + label +
            (if (contributorLabels.size >= 2) " (" + contributorLabels.joinToString(", ") + ")" else "")
    } else {
        null
    }

    Box(modifier = modifier) {
        Box(
            modifier = Modifier.fillMaxSize().height(20.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().then(
                    if (accessibilityLabel != null) {
                        Modifier.semantics { contentDescription = checkNotNull(accessibilityLabel) }
                    } else {
                        Modifier
                    },
                ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (rating != null && label != null) {
                    Icon(
                        Icons.Filled.Star,
                        contentDescription = null,
                        tint = Color(0xFFF0BE5B),
                        modifier = Modifier.size(10.dp),
                    )
                    Spacer(Modifier.width(2.dp))
                    Text(
                        label,
                        fontSize = 10.5.sp,
                        lineHeight = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (rating.scope == RatingScope.WORK && workTagText != null) {
                        Text(
                            " · $workTagText",
                            fontSize = 9.5.sp,
                            lineHeight = 14.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                } else if (unratedFallbackText != null) {
                    Text(
                        unratedFallbackText,
                        fontSize = 10.sp,
                        lineHeight = 14.sp,
                        fontWeight = FontWeight.Normal,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    Spacer(Modifier.fillMaxSize())
                }
            }
        }
    }
}

@Composable
internal fun CardPublishedRating(
    resolved: ResolvedCardRating?,
    nativeFallback: AttributedRating? = null,
    workTagText: String? = null,
    modifier: Modifier = Modifier,
) {
    val rating = resolved?.display ?: nativeFallback?.takeIf { it.isPublished() }
    PublishedCardRatingSlot(
        rating = rating,
        workTagText = workTagText,
        contributorLabels = resolved?.contributors?.map { it.label } ?: listOfNotNull(rating?.provider),
        unratedFallbackText = null,
        modifier = modifier,
    )
}

internal fun bookAttributedRating(book: org.readaloud.app.domain.model.Book, providerLabel: String): AttributedRating? =
    book.rating?.let { score ->
        AttributedRating(
            provider = providerLabel,
            score = score,
            scale = 5.0,
            voteCount = book.ratingCount,
            scope = RatingScope.RECORDING,
        ).takeIf { it.isPublished() }
    }
