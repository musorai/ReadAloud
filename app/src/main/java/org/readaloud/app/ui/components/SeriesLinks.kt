// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.components

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.List
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.ExternalListing
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.ShelfItem
import org.readaloud.app.ui.navigation.Screen

internal val LocalSeriesRoute = staticCompositionLocalOf<((String) -> Unit)?> { null }

@Composable
internal fun SeriesLink(book: Book) =
    SeriesLink(book.source, book.id, book.seriesName, book.seriesId, book.seriesPosition)

@Composable
internal fun SeriesLink(source: BookSource, origin: String, name: String?, id: String?, position: String?) {
    if (name.isNullOrBlank()) return
    SeriesButton(name, position, seriesRoute(source, origin, name, id))
}

private fun seriesRoute(source: BookSource, origin: String, name: String, id: String?) =
    when {
        !id.isNullOrBlank() && source in setOf(BookSource.ABS_SERVER, BookSource.KNIGAVUHE, BookSource.AKNINGA) ->
            Screen.SeriesDetail.createRoute(source.name, id, name, origin)
        else -> Screen.SeriesSearch.createRoute(source.name, name)
    }

@Composable
internal fun SeriesLink(listing: ExternalListing) {
    if (listing.provider != ExternalProviderId.AUDIBLE) return
    listing.series.forEach {
        SeriesButton(it.name, it.position, listing.routeToSeries(it.id, it.name))
    }
}

@Composable
private fun SeriesButton(name: String, position: String?, route: String) {
    val navigate = LocalSeriesRoute.current ?: return
    TextButton(onClick = { navigate(route) }, modifier = Modifier.testTag("series.link")) {
        Icon(Icons.Default.List, contentDescription = androidx.compose.ui.res.stringResource(org.readaloud.app.R.string.following_type_series))
        Spacer(Modifier.width(4.dp))
        Text(seriesLabel(name, position),
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

private fun ExternalListing.routeToSeries(id: String, name: String) =
    Screen.ListingSeries.routeFor(storefront, id, listingId, name)

/** Keep the full series names behind one Home overflow action, even for multi-series editions. */
@Composable
internal fun SeriesMenuItems(item: ShelfItem, dismiss: () -> Unit) {
    val navigate = LocalSeriesRoute.current ?: return
    @Composable
    fun entry(name: String, position: String?, route: String) {
        DropdownMenuItem(
            modifier = Modifier.testTag("series.link"),
            leadingIcon = { Icon(Icons.Default.List,
                androidx.compose.ui.res.stringResource(org.readaloud.app.R.string.following_type_series)) },
            text = { Text(seriesLabel(name, position)) },
            onClick = { dismiss(); navigate(route) },
        )
    }
    item.book?.let { book ->
        book.seriesName?.takeIf(String::isNotBlank)?.let { name ->
            entry(name, book.seriesPosition, seriesRoute(book.source, book.id, name, book.seriesId))
        }
    }
    item.externalListing?.takeIf { it.provider == ExternalProviderId.AUDIBLE }?.let { listing ->
        listing.series.distinctBy { seriesLabel(it.name, it.position) }.forEach {
            entry(it.name, it.position, listing.routeToSeries(it.id, it.name))
        }
    }
}

private fun seriesLabel(name: String, position: String?) =
    listOfNotNull(position?.takeIf(String::isNotBlank), name).joinToString(" · ")
