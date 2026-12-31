// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.NumberFormat
import org.readaloud.app.R
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.RatingScope
import org.readaloud.app.domain.model.RatingsPresentation
import org.readaloud.app.domain.model.SourceRatingEntry
import org.readaloud.app.domain.model.isValidProviderRatingUrl
import org.readaloud.app.ui.screens.discovery.DiscoverV2Tags
import org.readaloud.app.ui.screens.discovery.DiscoveryBookTags
import org.readaloud.app.ui.screens.search.sourceLabelRes

@Composable
internal fun RatingsSection(
    presentation: RatingsPresentation,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!presentation.hasAnyPublishedRating) return

    var showHow by rememberSaveable { mutableStateOf(false) }
    val locale = LocalConfiguration.current.locales[0]
    val group = presentation.primaryGroup
    val recRows = presentation.recording?.rows.orEmpty()
    val workRows = presentation.work?.rows.orEmpty()
    val renderWorkScopeInSummary = presentation.primaryIsCombined &&
        group?.scope == RatingScope.WORK && recRows.isEmpty()
    val renderWorkScopeAboveRows = workRows.isNotEmpty() && !renderWorkScopeInSummary
    val renderRecScopeInSummary = presentation.primaryIsCombined && group?.scope == RatingScope.RECORDING
    val renderRecScopeAboveRows = recRows.isNotEmpty() && !renderRecScopeInSummary

    @Composable
    fun ScopeCaption(textRes: Int) {
        Box(
            modifier = Modifier.fillMaxWidth().height(22.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(
                text = stringResource(textRes),
                fontSize = 11.sp,
                lineHeight = 15.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }

    Surface(
        modifier = modifier.then(Modifier.testTag(DiscoverV2Tags.RATINGS_CARD)),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
    ) {
        Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 7.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().height(20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.discovery_book_ratings),
                    fontSize = 15.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    modifier = Modifier
                        .height(20.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { showHow = !showHow }
                        .padding(horizontal = 8.dp)
                        .testTag(DiscoverV2Tags.RATINGS_HOW),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.discover_v2_how_combined),
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                    )
                }
            }
            if (showHow) {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(top = 7.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                        border = BorderStroke(
                            1.dp,
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                        ),
                    ) {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 7.dp, vertical = 7.dp)
                                .testTag(DiscoverV2Tags.RATINGS_HOW_BOX),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            listOf(
                                R.string.discover_v2_combined_explain_1,
                                R.string.discover_v2_combined_explain_2,
                                R.string.discover_v2_combined_explain_3,
                            ).forEach { textRes ->
                                Text(
                                    text = stringResource(textRes),
                                    fontSize = 9.4.sp,
                                    lineHeight = 13.7.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }

            if (presentation.primaryIsCombined && group != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(40.dp)
                        .testTag(DiscoverV2Tags.RATINGS_COMBINED_SUMMARY),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Filled.Star,
                            contentDescription = null,
                            tint = Color(0xFFF0BE5B),
                            modifier = Modifier.size(24.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = NumberFormat.getNumberInstance(locale).apply {
                                minimumFractionDigits = 1
                                maximumFractionDigits = 2
                            }.format(group.score),
                            fontSize = 24.sp,
                            lineHeight = 28.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = pluralStringResource(
                            if (group.scope == RatingScope.WORK) {
                                R.plurals.discover_v2_combined_work_sources_count
                            } else {
                                R.plurals.discover_v2_combined_sources_count
                            },
                            group.weightedSourceCount,
                            group.weightedSourceCount,
                        ),
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                    )
                }
                if (renderWorkScopeInSummary) ScopeCaption(R.string.rating_work_scope)
                if (renderRecScopeInSummary) ScopeCaption(R.string.rating_recording_scope)
            }

            Column(Modifier.fillMaxWidth().testTag(DiscoveryBookTags.RATING_ROW)) {
                if (recRows.isNotEmpty()) {
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                        modifier = Modifier.padding(vertical = 2.dp),
                    )
                }
                if (renderRecScopeAboveRows) ScopeCaption(R.string.rating_recording_scope)
                if (recRows.isNotEmpty() && workRows.isNotEmpty()) {
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                        modifier = Modifier.padding(vertical = 2.dp),
                    )
                }
                recRows.forEach { RatingSourceRow(it, onOpenUrl) }
                if (renderWorkScopeAboveRows) ScopeCaption(R.string.rating_work_scope)
                workRows.forEach { RatingSourceRow(it, onOpenUrl) }
            }

            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                modifier = Modifier.padding(vertical = 2.dp),
            )
            Box(
                modifier = Modifier.fillMaxWidth().height(21.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    text = stringResource(R.string.discover_v2_external_book_page),
                    fontSize = 10.5.sp,
                    lineHeight = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            presentation.linkOuts.forEach { link ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenUrl(link.url) }
                        .height(42.dp)
                        .testTag(DiscoverV2Tags.RATINGS_GOODREADS_LINK),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = link.label,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.discover_v2_linkout_tag),
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = stringResource(R.string.discover_v2_open_in_browser),
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.width(4.dp))
                        Icon(
                            Icons.AutoMirrored.Filled.OpenInNew,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RatingSourceRow(entry: SourceRatingEntry, onOpenUrl: (String) -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    val url = entry.detailUrl
    val urlOk = url != null && isValidProviderRatingUrl(entry.providerId, url)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (urlOk) Modifier.clickable { onOpenUrl(checkNotNull(url)) } else Modifier)
            .height(42.dp)
            .testTag(DiscoverV2Tags.ratingRowTag(entry.providerId, entry.storefront)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = ratingEntryLabel(entry),
            fontSize = 12.5.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = rowRatingLabel(entry.rating, locale).orEmpty(),
                fontSize = 11.sp,
                lineHeight = 15.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
            )
            if (urlOk) {
                Spacer(Modifier.width(4.dp))
                Icon(
                    Icons.AutoMirrored.Filled.OpenInNew,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}

@Composable
private fun ratingEntryLabel(entry: SourceRatingEntry): String {
    val bookSource = runCatching { BookSource.valueOf(entry.providerId) }.getOrNull()
    if (bookSource != null) return stringResource(sourceLabelRes(bookSource))
    return when (entry.providerId) {
        ExternalProviderId.AUDIBLE.name -> "Audible ${entry.storefront}"
        ExternalProviderId.APPLE_BOOKS.name -> "Apple Books ${entry.storefront}"
        ExternalProviderId.GOODREADS.name -> "Goodreads"
        else -> entry.label
    }
}
