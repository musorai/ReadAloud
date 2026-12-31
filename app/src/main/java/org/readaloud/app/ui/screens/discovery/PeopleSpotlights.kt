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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.readaloud.app.R
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.ExternalListing
import org.readaloud.app.domain.model.SeriesCrossMatcher
import org.readaloud.app.ui.components.BookCover
import org.readaloud.app.ui.components.monogramOf

enum class PeopleRole { AUTHOR, NARRATOR }

data class PeopleSpotlight(
    val role: PeopleRole,
    val displayName: String,
    val itemCount: Int,
    val poolLabel: String,
    val miniCovers: List<String>,
    val queryName: String,
)

private data class PeoplePoolItem(
    val id: String,
    val author: String?,
    val narrator: String?,
    val coverUrl: String?,
)

private data class PeoplePool(
    val label: String,
    val items: List<PeoplePoolItem>,
)

internal fun buildPeopleSpotlights(
    audibleListings: List<ExternalListing>,
    appleListings: List<ExternalListing>,
    litresBooks: List<Book>,
    poolLabels: Map<String, String>,
    maxPerRole: Int = 1,
): List<PeopleSpotlight> {
    val pools = listOf(
        PeoplePool(
            label = poolLabels["audible"] ?: "Audible",
            items = audibleListings.distinctBy { it.listingId }.map { listing ->
                PeoplePoolItem(listing.listingId, listing.author, listing.narrator, listing.coverUrl)
            },
        ),
        PeoplePool(
            label = poolLabels["apple"] ?: "Apple Books",
            items = appleListings.distinctBy { it.listingId }.map { listing ->
                PeoplePoolItem(listing.listingId, listing.author, listing.narrator, listing.coverUrl)
            },
        ),
        PeoplePool(
            label = poolLabels["litres"] ?: "Litres",
            items = litresBooks.distinctBy { it.id }.map { book ->
                PeoplePoolItem(book.id, book.author, book.narrator, book.coverUrl)
            },
        ),
    )
    return PeopleRole.entries.flatMap { role ->
        val candidates = pools.flatMap { pool -> peopleCandidatesFor(pool, role) }
        val preferred = candidates.filter { it.itemCount >= 3 && it.miniCovers.size >= 2 }
        val eligible = preferred.ifEmpty {
            candidates.filter { it.itemCount >= 2 && it.miniCovers.size >= 2 }
        }
        eligible.sortedWith(
            compareByDescending<PeopleSpotlight> { it.itemCount }.thenBy { it.displayName },
        ).take(maxPerRole.coerceAtLeast(0))
    }
}

private fun peopleCandidatesFor(pool: PeoplePool, role: PeopleRole): List<PeopleSpotlight> {
    val namedItems = pool.items.mapNotNull { item ->
        val displayName = when (role) {
            PeopleRole.AUTHOR -> item.author
            PeopleRole.NARRATOR -> item.narrator
        }?.trim().orEmpty()
        val normalizedName = SeriesCrossMatcher.normalizeName(displayName)
        if (normalizedName.isEmpty()) {
            null
        } else {
            Triple(normalizedName, displayName, item)
        }
    }
    return namedItems.groupBy { it.first }.values.map { group ->
        val displayName = group.first().second
        val groupItems = group.map { it.third }.distinctBy { it.id }
        val miniCovers = groupItems.mapNotNull { item ->
            item.coverUrl?.trim()?.takeIf { it.isNotEmpty() }
        }.distinct().take(3)
        PeopleSpotlight(
            role = role,
            displayName = displayName,
            itemCount = groupItems.size,
            poolLabel = pool.label,
            miniCovers = miniCovers,
            queryName = displayName,
        )
    }
}

@Composable
internal fun PeopleSpotlightsModule(
    spotlights: List<PeopleSpotlight>,
    onPersonClick: (PeopleSpotlight) -> Unit,
    onDirectoryClick: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().testTag(DiscoverV2Tags.MODULE_PEOPLE)) {
        DiscoverSectionHeader(
            title = stringResource(R.string.discover_v2_people_title),
            actions = {
                HeaderActionLink(
                    text = stringResource(R.string.discover_v2_directory),
                    onClick = onDirectoryClick,
                    modifier = Modifier.testTag(DiscoverV2Tags.PEOPLE_DIRECTORY),
                )
            },
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 3.dp, bottom = 9.dp),
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            spotlights.take(2).forEach { spot ->
                PeopleSpotlightCard(
                    spot = spot,
                    onPersonClick = onPersonClick,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun PeopleSpotlightCard(
    spot: PeopleSpotlight,
    onPersonClick: (PeopleSpotlight) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag(DiscoverV2Tags.cardTag("people", spot.role.name + "_" + spot.displayName))
                .clickable { onPersonClick(spot) }
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().height(34.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = monogramOf(spot.displayName),
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                    )
                }
                Column(Modifier.weight(1f)) {
                    val roleLabel = stringResource(
                        if (spot.role == PeopleRole.AUTHOR) {
                            R.string.discover_v2_role_author
                        } else {
                            R.string.discover_v2_role_narrator
                        },
                    )
                    val countText = pluralStringResource(
                        R.plurals.discover_v2_people_titles_count,
                        spot.itemCount,
                        spot.itemCount,
                    )
                    Text(
                        text = spot.displayName,
                        fontSize = 12.5.sp,
                        lineHeight = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.height(16.dp),
                    )
                    Text(
                        text = "$roleLabel · $countText",
                        fontSize = 10.sp,
                        lineHeight = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 3.dp).height(13.dp),
                    )
                }
            }
            Row(Modifier.height(60.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                spot.miniCovers.take(3).forEach { url ->
                    Box(Modifier.size(width = 40.dp, height = 60.dp)) {
                        BookCover(
                            coverUrl = url,
                            modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(6.dp)),
                            contentScale = ContentScale.Crop,
                        )
                    }
                }
            }
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                modifier = Modifier.height(23.dp),
            ) {
                Row(
                    modifier = Modifier.padding(start = 8.dp, end = 6.dp).fillMaxHeight(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.discover_v2_people_find),
                        fontSize = 10.sp,
                        lineHeight = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                    )
                    Icon(
                        Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(12.dp),
                    )
                }
            }
        }
    }
}
