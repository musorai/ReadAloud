package org.readaloud.app.ui.screens.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import org.readaloud.app.domain.model.Chapter

// Test tags follow the Phase 7 convention: screen.control
object BookDetailTags {
    const val PLAY = "detail.play"
    const val BOOKMARK = "detail.bookmark"
    const val CHAPTER_ROW = "detail.chapterRow"
    const val TITLE = "detail.title"
    const val RETRY = "detail.retry"
    const val ERROR = "detail.error"
}

@Composable
fun BookDetailScreen(
    onPlayClick: (chapterId: String?, positionMs: Long?) -> Unit,
    viewModel: BookDetailViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    when (state.status) {
        DetailStatus.Loading -> {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(modifier = Modifier.testTag("detail.loading"))
            }
        }

        DetailStatus.Error -> {
            Column(
                modifier = Modifier.fillMaxSize().padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = state.errorMessage ?: "Could not load this book",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag(BookDetailTags.ERROR),
                )
                Button(
                    onClick = viewModel::load,
                    modifier = Modifier.padding(top = 12.dp).testTag(BookDetailTags.RETRY),
                ) {
                    Text("Retry")
                }
            }
        }

        DetailStatus.Success -> {
            val details = state.details ?: return
            val book = details.book

            LazyColumn(modifier = Modifier.fillMaxSize()) {
                item(key = "header") {
                    Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            AsyncImage(
                                model = book.coverUrl,
                                contentDescription = null,
                                modifier = Modifier
                                    .size(96.dp)
                                    .clip(RoundedCornerShape(8.dp)),
                            )
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(start = 16.dp),
                            ) {
                                Text(
                                    text = book.title,
                                    style = MaterialTheme.typography.titleLarge,
                                    modifier = Modifier.testTag(BookDetailTags.TITLE),
                                )
                                Text(
                                    text = book.author,
                                    style = MaterialTheme.typography.bodyLarge,
                                )
                                book.genre?.let { genre ->
                                    Text(
                                        text = genre,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            IconButton(
                                onClick = viewModel::toggleBookmark,
                                modifier = Modifier.testTag(BookDetailTags.BOOKMARK),
                            ) {
                                Icon(
                                    imageVector = if (state.isBookmarked) Icons.Filled.Bookmark else Icons.Filled.BookmarkBorder,
                                    contentDescription = if (state.isBookmarked) "Remove bookmark" else "Add bookmark",
                                    tint = if (state.isBookmarked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Button(
                                onClick = {
                                    val resume = state.resumePosition
                                    onPlayClick(resume?.chapterId, resume?.positionMs ?: -1L)
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag(BookDetailTags.PLAY),
                            ) {
                                Icon(Icons.Filled.PlayArrow, contentDescription = null)
                                Text(
                                    text = if (state.resumePosition != null) "Resume" else "Play",
                                    modifier = Modifier.padding(start = 8.dp),
                                )
                            }
                            // Download arrives with Phase 4 (Task 4.2)
                        }

                        book.description?.let { html ->
                            Text(
                                text = html.toAnnotatedString(),
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(top = 16.dp),
                            )
                        }

                        Text(
                            text = "${details.chapters.size} chapters",
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.padding(top = 16.dp, bottom = 8.dp),
                        )
                    }
                }

                items(count = details.chapters.size) { index ->
                    val chapter = details.chapters[index]
                    ChapterRow(
                        chapter = chapter,
                        isResumeChapter = state.resumePosition?.chapterId == chapter.id,
                        onClick = { onPlayClick(chapter.id, -1L) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ChapterRow(
    chapter: Chapter,
    isResumeChapter: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("${BookDetailTags.CHAPTER_ROW}.${chapter.id}")
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "${chapter.position}.",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(end = 12.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = chapter.title,
                style = MaterialTheme.typography.bodyLarge,
            )
            chapter.durationMs?.let { duration ->
                Text(
                    text = duration.toChapterDurationLabel(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (isResumeChapter) {
            Text(
                text = "Resume here",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        OutlinedButton(onClick = onClick) {
            Text("Play")
        }
    }
}

private fun Long.toChapterDurationLabel(): String {
    val totalSeconds = this / 1000
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        "%d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%d:%02d".format(minutes, seconds)
    }
}

/** Renders the API's HTML description as plain text (Task 2.5). */
private fun String.toAnnotatedString(): AnnotatedString =
    try {
        AnnotatedString(
            androidx.core.text.HtmlCompat.fromHtml(
                this,
                androidx.core.text.HtmlCompat.FROM_HTML_MODE_LEGACY,
            ).toString().trim()
        )
    } catch (e: Exception) {
        AnnotatedString(this)
    }