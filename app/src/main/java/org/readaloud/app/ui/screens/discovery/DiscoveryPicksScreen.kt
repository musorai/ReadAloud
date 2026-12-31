// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.discovery

import org.readaloud.app.ui.components.SeriesLink
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.readaloud.app.R
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.ProfileKind
import org.readaloud.app.domain.model.ShelfItem
import org.readaloud.app.domain.model.isPublished
import org.readaloud.app.ui.components.BookCover
import org.readaloud.app.ui.screens.home.HomeViewModel
import org.readaloud.app.ui.screens.mybooks.CollectionMenu
import org.readaloud.app.ui.screens.search.sourceLabelRes

@Composable
fun DiscoveryPicksScreen(
    profileId: String?,
    home: HomeViewModel,
    onProfiles: () -> Unit,
    onEdit: (String) -> Unit,
    onSaveFilters: (String, String, Int?, Boolean) -> Unit,
    onBook: (Book, needsAccessCheck: Boolean) -> Unit,
    onListing: (ShelfItem) -> Unit,
    model: DiscoveryProfilesViewModel = hiltViewModel(),
) {
    val homeState by home.uiState.collectAsStateWithLifecycle()
    val profiles = homeState.profiles
    val profile = profiles.profiles.firstOrNull { it.id == (profileId ?: profiles.activeId) } ?: profiles.profiles.first()
    // Switching between profiles should restore each list and its temporary
    // filters independently, including after a trip to book detail.
    val saved = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    saved.SaveableStateProvider(profile.id) {
        val labels = profileLabels()
        val nativeChart = profile.kind == ProfileKind.BESTSELLERS
        val topRated = profile.kind == ProfileKind.TOP_RATED
        val fixedOrder = nativeChart || topRated
        val externalRatings = topRated && profile.maxMinutes == null &&
            profile.allowsExternal(homeState.includeExternalInRecommendations)
        val loading = externalRatings && homeState.loadingRatings.any { it in profile.ratingProviders }
        var temporarySort by rememberSaveable(profile.id) { mutableStateOf<Boolean?>(null) }
        val alphabetic = temporarySort ?: profile.sortByTitle
        var filterText by rememberSaveable(profile.id) { mutableStateOf("") }
        var shortOnly by rememberSaveable(profile.id) { mutableStateOf(false) }
        val profileItems = homeState.profileItems[profile.id].orEmpty()
        val sourceFilter = homeState.ratingFilters[profile.id]
        val ranked = profileItems.fromRatingSource(sourceFilter).filter { item ->
            val book = item.book
            val listing = item.externalListing
            val names = listOfNotNull(book?.title, book?.author, book?.narrator, listing?.title, listing?.author, listing?.narrator)
            (filterText.isBlank() || names.any { it.contains(filterText.trim(), ignoreCase = true) }) &&
                (!shortOnly || book?.durationMs?.let { it <= 600 * 60_000L } == true)
        }
        val visible = if (alphabetic && !fixedOrder) {
            ranked.sortedBy { it.book?.title?.lowercase(java.util.Locale.ROOT) }
        } else ranked

        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item(key = "profile_controls") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (profileId == null) {
                        CollectionMenu(displayName(profile, labels), "picks.profile") {
                            profiles.profiles.forEach { available ->
                                item(displayName(available, labels)) { model.select(available.id) }
                            }
                        }
                    } else {
                        Text(displayName(profile, labels), style = MaterialTheme.typography.titleLarge)
                    }
                    TextButton(onClick = { onEdit(profile.id) }) { Text(stringResource(R.string.profiles_edit)) }
                    TextButton(onClick = onProfiles, modifier = Modifier.testTag("picks.manage")) {
                        Text(stringResource(R.string.profiles_manage))
                    }
                }
                if (topRated) {
                    Text(stringResource(R.string.profile_top_order, org.readaloud.app.domain.model.PopularRanking.MIN_VOTES),
                        style = MaterialTheme.typography.bodySmall)
                } else if (nativeChart) {
                    Text(stringResource(R.string.chart_bestsellers_order),
                        style = MaterialTheme.typography.bodySmall)
                }
                if (topRated) {
                    RatingSourceFilters(profileItems, sourceFilter, { home.filterRatings(profile.id, it) })
                    if (loading) Text(stringResource(R.string.profile_loading_ratings))
                    val missing = homeState.unavailableRatings.intersect(profile.ratingProviders)
                    if (externalRatings && missing.isNotEmpty()) Text(stringResource(R.string.profile_missing_ratings,
                        missing.joinToString { it.displayName }), style = MaterialTheme.typography.bodySmall)
                }
                if (!nativeChart && (homeState.partialCatalogue || homeState.partialAvailability || homeState.newReleasesError)) {
                    Text(stringResource(R.string.profile_incomplete), style = MaterialTheme.typography.bodySmall)
                }
                OutlinedTextField(
                    value = filterText, onValueChange = { filterText = it.take(300) },
                    label = { Text(stringResource(R.string.picks_filter_title)) },
                    singleLine = true, modifier = Modifier.fillMaxWidth().testTag("picks.filter"),
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!nativeChart) FilterChip(shortOnly, { shortOnly = !shortOnly },
                        label = { Text(stringResource(R.string.picks_under_ten_hours)) })
                    if (filterText.isNotBlank() || shortOnly || alphabetic != profile.sortByTitle) {
                        TextButton(onClick = {
                            onSaveFilters(profile.id, filterText.trim(), 600.takeIf { shortOnly }, alphabetic)
                        }) {
                            Text(stringResource(R.string.picks_save_profile))
                        }
                    }
                }
                if (!fixedOrder) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(!alphabetic, { temporarySort = false }, label = { Text(stringResource(R.string.profile_sort_ranked)) })
                    FilterChip(alphabetic, { temporarySort = true }, label = { Text(stringResource(R.string.profile_sort_title)) })
                }
            }
            if (visible.isEmpty() && !loading) item(key = "profile_empty") {
                Text(stringResource(if (nativeChart) R.string.profile_no_chart else R.string.profile_no_picks),
                    modifier = Modifier.testTag("picks.empty"))
            }
            items(visible, key = {
                it.book?.let { book -> "${book.source.name}:${book.id}" }
                    ?: it.externalListing?.let { listing -> "${listing.provider.name}:${listing.storefront}:${listing.listingId}" }.orEmpty()
            }) { result ->
                val book = result.book
                val listing = result.externalListing
                val name = book?.title ?: listing?.title.orEmpty()
                Row(Modifier.fillMaxWidth().clickable {
                    if (book != null) onBook(book, result.needsAccessCheck) else if (listing != null) onListing(result)
                }.padding(vertical = 8.dp).testTag("picks.result"),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    BookCover(book?.coverUrl ?: listing?.coverUrl, Modifier.size(54.dp, 76.dp))
                    Column(Modifier.weight(1f)) {
                        Text(name,
                            style = MaterialTheme.typography.titleMedium)
                        val source = book?.let { stringResource(sourceLabelRes(it.source)) } ?: listing?.provider?.displayName.orEmpty()
                        val author = book?.author ?: listing?.author.orEmpty()
                        Text(listOf(source, author).filter(String::isNotBlank).joinToString(" · "))
                        book?.let { SeriesLink(it) }
                        listing?.let { SeriesLink(it) }
                        val score = listing?.rating ?: book?.rating?.let {
                            org.readaloud.app.domain.model.AttributedRating(source, it, 5.0, book.ratingCount,
                                org.readaloud.app.domain.model.RatingScope.RECORDING)
                        }
                        if (score?.isPublished() == true) {
                            org.readaloud.app.ui.components.PublishedRating(score, book?.narrator ?: listing?.narrator, detailed = true)
                        } else if (listing != null) {
                            Text(stringResource(R.string.chart_no_published_rating), style = MaterialTheme.typography.bodySmall)
                        }
                        result.reasonLabelRes?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall) }
                        if (result.needsAccessCheck) Text(stringResource(R.string.discovery_book_find_copy))
                    }
                }
            }
        }
    }
}

private fun ShelfItem.ratingSource() = externalListing?.provider?.name ?: "catalogues"

internal fun List<ShelfItem>.fromRatingSource(source: String?): List<ShelfItem> =
    if (source == null) this else filter { it.ratingSource() == source }.ifEmpty { this }

/** Count the full profile, even where Home only has room for the first ten. */
@Composable
internal fun RatingSourceFilters(
    items: List<ShelfItem>,
    selected: String?,
    onSelect: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val counts = items.groupingBy { it.ratingSource() }.eachCount()
    if (counts.size < 2) return
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(selected !in counts, { onSelect(null) },
            label = { Text(stringResource(R.string.search_external_all_sources)) },
            modifier = Modifier.testTag("ratings.all"))
        val providers = org.readaloud.app.domain.model.ExternalProviderId.entries
        for (key in providers.map { it.name } + "catalogues") {
            val count = counts[key] ?: continue
            val label = providers.firstOrNull { it.name == key }?.displayName
                ?: stringResource(R.string.profile_rating_catalogues)
            FilterChip(selected == key, { onSelect(if (selected == key) null else key) },
                label = { Text("$label ($count)") }, modifier = Modifier.testTag("ratings.$key"))
        }
    }
}
