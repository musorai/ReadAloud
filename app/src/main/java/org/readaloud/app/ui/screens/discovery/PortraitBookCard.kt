// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.discovery

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.readaloud.app.R
import org.readaloud.app.domain.model.AttributedRating
import org.readaloud.app.domain.model.isPublished
import org.readaloud.app.ui.components.BookCover
import org.readaloud.app.ui.components.PublishedCardRatingSlot

enum class PortraitCardBodyStyle { METRIC_FIRST, SOURCE_CHIP_FIRST, SERIES_LINE }

/** Shared fixed-height portrait card used by every Discover v2 rail. */
@Composable
internal fun PortraitBookCard(
    coverUrl: String?,
    title: String,
    author: String?,
    bodyStyle: PortraitCardBodyStyle,
    rating: AttributedRating?,
    contributorLabels: List<String>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    badgeText: String? = null,
    coverPillText: String? = null,
    sourceLabel: String = "",
    sideMeta: String? = null,
    seriesLine: String? = null,
    sourceBottomText: String? = null,
    workTagText: String = stringResource(R.string.discover_v2_book_rating_short),
    unratedFallbackText: String? = null,
    coverContentDescriptionTag: Modifier = Modifier,
    badgeModifier: Modifier = Modifier,
    coverPillModifier: Modifier = Modifier,
    ratingModifier: Modifier = Modifier,
    sourceTextModifier: Modifier = Modifier,
) {
    val cardOuterHeightDp = when (bodyStyle) {
        PortraitCardBodyStyle.METRIC_FIRST -> 228.dp
        PortraitCardBodyStyle.SOURCE_CHIP_FIRST -> 234.dp
        PortraitCardBodyStyle.SERIES_LINE -> 229.dp
    }
    val publishedRating = rating?.takeIf { it.isPublished() }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        modifier = modifier.width(125.dp).height(cardOuterHeightDp),
    ) {
        Column(Modifier.fillMaxSize().clickable(onClick = onClick)) {
            Box(Modifier.fillMaxWidth().height(123.dp)) {
                BookCover(
                    coverUrl = coverUrl,
                    modifier = Modifier.fillMaxSize().then(coverContentDescriptionTag),
                    contentScale = ContentScale.Crop,
                )
                if (badgeText != null) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(6.dp)
                            .defaultMinSize(minWidth = 23.dp)
                            .height(22.dp)
                            .clip(RoundedCornerShape(7.dp))
                            .background(Color(0xDB0F1410))
                            .then(badgeModifier),
                    ) {
                        Text(
                            text = badgeText,
                            color = Color.White,
                            fontSize = 11.sp,
                            lineHeight = 14.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 6.dp),
                        )
                    }
                }
                if (coverPillText != null) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(6.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xDB141E17))
                            .then(coverPillModifier)
                            .padding(horizontal = 5.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = coverPillText,
                            color = Color(0xFFD8F2D5),
                            fontSize = 10.sp,
                            lineHeight = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Column(
                Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 7.dp, bottom = 9.dp),
            ) {
                Text(
                    text = title,
                    fontSize = 12.sp,
                    lineHeight = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.height(30.dp),
                )
                if (bodyStyle == PortraitCardBodyStyle.SERIES_LINE) {
                    Box(Modifier.fillMaxWidth().padding(top = 3.dp).height(14.dp)) {
                        Text(
                            text = seriesLine.orEmpty(),
                            fontSize = 10.sp,
                            lineHeight = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Box(Modifier.fillMaxWidth().padding(top = 3.dp).height(14.dp)) {
                    if (!author.isNullOrBlank()) {
                        Text(
                            text = author,
                            fontSize = 10.5.sp,
                            lineHeight = 14.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                when (bodyStyle) {
                    PortraitCardBodyStyle.METRIC_FIRST -> {
                        PublishedCardRatingSlot(
                            rating = publishedRating,
                            workTagText = workTagText,
                            contributorLabels = contributorLabels,
                            unratedFallbackText = null,
                            modifier = Modifier.fillMaxWidth().height(24.dp).padding(top = 4.dp)
                                .then(ratingModifier),
                        )
                        Box(Modifier.fillMaxWidth().padding(top = 3.dp).height(13.dp)) {
                            if (sourceBottomText != null) {
                                Text(
                                    text = sourceBottomText,
                                    fontSize = 9.5.sp,
                                    lineHeight = 13.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.fillMaxWidth().then(sourceTextModifier),
                                )
                            }
                        }
                    }
                    PortraitCardBodyStyle.SOURCE_CHIP_FIRST -> {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 5.dp).height(17.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Surface(
                                shape = RoundedCornerShape(5.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                                border = BorderStroke(
                                    1.dp,
                                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                                ),
                                modifier = Modifier.height(16.dp),
                            ) {
                                Box(
                                    Modifier.padding(horizontal = 4.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = sourceLabel,
                                        fontSize = 9.sp,
                                        lineHeight = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (!sideMeta.isNullOrBlank()) {
                                Text(
                                    text = sideMeta,
                                    fontSize = 9.5.sp,
                                    lineHeight = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                            }
                        }
                        PublishedCardRatingSlot(
                            rating = publishedRating,
                            workTagText = workTagText,
                            contributorLabels = contributorLabels,
                            unratedFallbackText = unratedFallbackText,
                            modifier = Modifier.fillMaxWidth().height(24.dp).padding(top = 4.dp)
                                .then(ratingModifier),
                        )
                    }
                    PortraitCardBodyStyle.SERIES_LINE -> {
                        PublishedCardRatingSlot(
                            rating = publishedRating,
                            workTagText = workTagText,
                            contributorLabels = contributorLabels,
                            unratedFallbackText = null,
                            modifier = Modifier.fillMaxWidth().height(24.dp).padding(top = 4.dp)
                                .then(ratingModifier),
                        )
                    }
                }
            }
        }
    }
}
