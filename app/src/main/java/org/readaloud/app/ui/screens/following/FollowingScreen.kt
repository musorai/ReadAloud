// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.following

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.readaloud.app.R
import org.readaloud.app.domain.model.Follow
import org.readaloud.app.domain.model.FollowEntityType

object FollowingTags {
    const val ROW = "following.row"
    const val UNFOLLOW = "following.unfollow"
    const val SECTION = "following.section"
    const val EMPTY = "following.empty"
}

/**
 * Phase 12: following management. Follows group by entity type; each row can be
 * unfollowed. Reached from Library; a pushed screen with the standard back arrow.
 */
@Composable
fun FollowingScreen(
    onBack: () -> Unit,
    viewModel: FollowingViewModel = hiltViewModel(),
) {
    val follows by viewModel.follows.collectAsStateWithLifecycle()

    if (follows.isEmpty()) {
        Column(
            modifier = Modifier.fillMaxSize().padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = stringResource(R.string.following_empty),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.testTag(FollowingTags.EMPTY),
            )
        }
        return
    }

    val grouped = follows.groupBy { it.type }
    LazyColumn(modifier = Modifier.fillMaxSize()) {
        FollowEntityType.entries.forEach { type ->
            val typeFollows = grouped[type].orEmpty()
            if (typeFollows.isNotEmpty()) {
                item(key = "header-${type.name}") {
                    Text(
                        text = stringResource(type.titleRes()),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, top = 16.dp, bottom = 4.dp)
                            .testTag("${FollowingTags.SECTION}.${type.name}"),
                    )
                }
                items(typeFollows, key = { it.id }) { follow ->
                    FollowRow(
                        follow = follow,
                        onUnfollow = { viewModel.unfollow(follow) },
                    )
                    HorizontalDivider()
                }
            }
        }
    }
}

@Composable
private fun FollowRow(
    follow: Follow,
    onUnfollow: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .testTag("${FollowingTags.ROW}.${follow.id}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = follow.displayName, style = MaterialTheme.typography.bodyLarge)
            // Follow identity is provider-scoped, so the source name stays visible.
            Text(
                text = stringResource(follow.source.labelRes()),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(
            onClick = onUnfollow,
            modifier = Modifier.testTag("${FollowingTags.UNFOLLOW}.${follow.id}"),
        ) {
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = stringResource(R.string.following_unfollow),
            )
        }
    }
}

@Composable
private fun FollowEntityType.titleRes(): Int = when (this) {
    FollowEntityType.AUTHOR -> R.string.following_type_authors
    FollowEntityType.SERIES -> R.string.following_type_series
    FollowEntityType.NARRATOR -> R.string.following_type_narrators
    FollowEntityType.GENRE -> R.string.following_type_genres
    // An update-reason type, never a follow row; the branch exists only to
    // keep the exhaustive mapping total.
    FollowEntityType.AVAILABILITY_FOUND -> R.string.following_type_availability
}

private fun org.readaloud.app.domain.model.BookSource.labelRes(): Int = when (this) {
    org.readaloud.app.domain.model.BookSource.AKNINGA -> R.string.search_source_akniga
    org.readaloud.app.domain.model.BookSource.ABS_SERVER -> R.string.search_source_abs
    org.readaloud.app.domain.model.BookSource.LIBRIVOX -> R.string.search_source_librivox
    org.readaloud.app.domain.model.BookSource.INTERNET_ARCHIVE -> R.string.search_source_internet_archive
    org.readaloud.app.domain.model.BookSource.KNIGAVUHE -> R.string.search_source_knigavuhe
    org.readaloud.app.domain.model.BookSource.YANDEX_BOOKS -> R.string.search_source_yandex_books
    org.readaloud.app.domain.model.BookSource.LITRES -> R.string.search_source_litres
    org.readaloud.app.domain.model.BookSource.LIBRO_FM -> R.string.search_source_libro_fm
    org.readaloud.app.domain.model.BookSource.YOUTUBE -> R.string.search_source_youtube
}