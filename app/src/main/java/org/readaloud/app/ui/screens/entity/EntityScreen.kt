package org.readaloud.app.ui.screens.entity

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.readaloud.app.R
import org.readaloud.app.domain.model.Book

object EntityTags {
    const val TITLE = "entity.title"
    const val KIND = "entity.kind"
    const val FOLLOW = "entity.follow"
    const val BOOK_ROW = "entity.bookRow"
    const val LOADING = "entity.loading"
    const val EMPTY = "entity.empty"
    const val UNSUPPORTED = "entity.unsupported"
}

/**
 * Phase 12: entity page (product doc section 4.1/4.3). Header carries the
 * entity name and its provider-scoped follow toggle; the list shows the books
 * the source itself attributes to this entity.
 */
@Composable
fun EntityScreen(
    onBookClick: (Book) -> Unit,
    viewModel: EntityViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = viewModel.name,
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.testTag(EntityTags.TITLE),
                )
                Text(
                    text = stringResource(viewModel.kind.labelRes()),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag(EntityTags.KIND),
                )
            }
            IconButton(
                onClick = viewModel::toggleFollow,
                modifier = Modifier.testTag(EntityTags.FOLLOW),
            ) {
                Icon(
                    imageVector = if (state.isFollowed) Icons.Filled.Star else Icons.Outlined.StarBorder,
                    contentDescription = stringResource(
                        if (state.isFollowed) R.string.detail_unfollow else R.string.detail_follow,
                    ),
                    tint = if (state.isFollowed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        when {
            state.loading -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(modifier = Modifier.testTag(EntityTags.LOADING))
                }
            }

            state.unsupported -> {
                Text(
                    text = stringResource(R.string.entity_unsupported),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier
                        .padding(16.dp)
                        .testTag(EntityTags.UNSUPPORTED),
                )
            }

            state.books.isEmpty() -> {
                Text(
                    text = stringResource(R.string.entity_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier
                        .padding(16.dp)
                        .testTag(EntityTags.EMPTY),
                )
            }

            else -> {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(state.books, key = { "${it.source.name}:${it.id}" }) { book ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp)
                                .testTag("${EntityTags.BOOK_ROW}.${book.source.name}.${book.id}")
                                .clickable { onBookClick(book) },
                        ) {
                            Text(
                                // Series pages show the provider's own sequence
                                // label verbatim ("1.5" stays "1.5"); no row ever
                                // invents a position.
                                text = book.seriesPosition?.let { "$it · ${book.title}" } ?: book.title,
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (book.author.isNotBlank()) {
                                Text(
                                    text = book.author,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    }
}

private fun org.readaloud.app.domain.model.EntityPageKind.labelRes(): Int = when (this) {
    org.readaloud.app.domain.model.EntityPageKind.AUTHOR -> R.string.following_type_authors
    org.readaloud.app.domain.model.EntityPageKind.SERIES -> R.string.following_type_series
    org.readaloud.app.domain.model.EntityPageKind.NARRATOR -> R.string.following_type_narrators
    org.readaloud.app.domain.model.EntityPageKind.GENRE -> R.string.following_type_genres
}