package org.readaloud.app.ui.components

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.List
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.ExternalListing
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.ui.navigation.Screen

internal val LocalSeriesRoute = staticCompositionLocalOf<((String) -> Unit)?> { null }

@Composable
internal fun SeriesLink(book: Book) =
    SeriesLink(book.source, book.id, book.seriesName, book.seriesId, book.seriesPosition)

@Composable
internal fun SeriesLink(source: BookSource, origin: String, name: String?, id: String?, position: String?) {
    if (name.isNullOrBlank()) return
    val route = when {
        !id.isNullOrBlank() && source in setOf(BookSource.ABS_SERVER, BookSource.KNIGAVUHE, BookSource.AKNINGA) ->
            Screen.SeriesDetail.createRoute(source.name, id, name, origin)
        else -> Screen.SeriesSearch.createRoute(source.name, name)
    }
    SeriesButton(name, position, route)
}

@Composable
internal fun SeriesLink(listing: ExternalListing) {
    if (listing.provider != ExternalProviderId.AUDIBLE) return
    listing.series.forEach {
        SeriesButton(it.name, it.position, Screen.ListingSeries.routeFor(listing.storefront, it.id, listing.listingId, it.name))
    }
}

@Composable
private fun SeriesButton(name: String, position: String?, route: String) {
    val navigate = LocalSeriesRoute.current ?: return
    TextButton(onClick = { navigate(route) }, modifier = Modifier.testTag("series.link")) {
        Icon(Icons.Default.List, contentDescription = androidx.compose.ui.res.stringResource(org.readaloud.app.R.string.following_type_series))
        Spacer(Modifier.width(4.dp))
        Text(listOfNotNull(position?.takeIf(String::isNotBlank), name).joinToString(" · "),
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}
