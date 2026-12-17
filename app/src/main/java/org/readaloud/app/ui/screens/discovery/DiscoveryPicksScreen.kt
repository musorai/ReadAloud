package org.readaloud.app.ui.screens.discovery

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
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
import org.readaloud.app.domain.model.ExternalListing
import org.readaloud.app.domain.model.ProfileKind
import org.readaloud.app.ui.screens.home.HomeViewModel
import org.readaloud.app.ui.screens.mybooks.CollectionMenu
import org.readaloud.app.ui.screens.search.sourceLabelRes

@Composable
fun DiscoveryPicksScreen(
    profileId: String?,
    home: HomeViewModel,
    onProfiles: () -> Unit,
    onEdit: (String) -> Unit,
    onBook: (Book, needsAccessCheck: Boolean) -> Unit,
    onListing: (ExternalListing) -> Unit,
    model: DiscoveryProfilesViewModel = hiltViewModel(),
) {
    val homeState by home.uiState.collectAsStateWithLifecycle()
    val profiles = homeState.profiles
    val profile = profiles.profiles.firstOrNull { it.id == (profileId ?: profiles.activeId) } ?: profiles.profiles.first()
    val labels = profileLabels()
    val nativeChart = profile.kind == ProfileKind.BESTSELLERS
    var alphabetic by rememberSaveable(profile.id) { mutableStateOf(false) }
    val ranked = homeState.profileItems[profile.id].orEmpty()
    val visible = if (alphabetic && !nativeChart) ranked.sortedBy { it.book?.title?.lowercase() } else ranked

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
                TextButton(onClick = { onEdit(profile.id) }) { Text(stringResource(R.string.profile_filters)) }
                TextButton(onClick = onProfiles, modifier = Modifier.testTag("picks.manage")) {
                    Text(stringResource(R.string.profiles_manage))
                }
            }
            if (!nativeChart) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!alphabetic, { alphabetic = false }, label = { Text(stringResource(R.string.profile_sort_ranked)) })
                FilterChip(alphabetic, { alphabetic = true }, label = { Text(stringResource(R.string.profile_sort_title)) })
            }
        }
        if (visible.isEmpty()) item(key = "profile_empty") {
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
            Column(Modifier.fillMaxWidth().clickable {
                if (book != null) onBook(book, result.needsAccessCheck) else if (listing != null) onListing(listing)
            }.padding(vertical = 8.dp).testTag("picks.result")) {
                Text(result.providerRank?.let { stringResource(R.string.chart_position, it, name) } ?: name,
                    style = MaterialTheme.typography.titleMedium)
                val source = book?.let { stringResource(sourceLabelRes(it.source)) } ?: listing?.provider?.name.orEmpty()
                val author = book?.author ?: listing?.author.orEmpty()
                Text(listOf(source, author).filter(String::isNotBlank).joinToString(" · "))
                result.reasonLabelRes?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall) }
                if (result.needsAccessCheck) Text(stringResource(R.string.discovery_book_find_copy))
            }
        }
    }
}
