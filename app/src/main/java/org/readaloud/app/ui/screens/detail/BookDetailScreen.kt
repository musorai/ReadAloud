package org.readaloud.app.ui.screens.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import org.readaloud.app.R
import org.readaloud.app.domain.model.personalRatingKey
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.ui.components.YandexAuthDialog
import org.readaloud.app.domain.model.Chapter
import org.readaloud.app.ui.screens.search.sourceLabelRes
import androidx.compose.foundation.background

// Test tags follow the Phase 7 convention: screen.control
object BookDetailTags {
    const val PLAY = "detail.play"
    const val BOOKMARK = "detail.bookmark"
    const val DOWNLOAD_ALL = "detail.downloadAll"
    const val DOWNLOAD_CHAPTER = "detail.downloadChapter"
    const val DOWNLOAD_PROGRESS = "detail.downloadProgress"
    const val DOWNLOAD_FAILED = "detail.downloadFailed"
    const val DOWNLOAD_RETRY = "detail.downloadRetry"
    const val DOWNLOAD_CANCEL = "detail.downloadCancel"
    const val CHAPTER_ROW = "detail.chapterRow"
    const val TITLE = "detail.title"
    const val RETRY = "detail.retry"
    const val ERROR = "detail.error"
    const val FALLBACK = "detail.fallback"
    const val COPY_SERVER = "detail.copyServer"
    const val FOLLOW_AUTHOR = "detail.followAuthor"
    const val FOLLOW_NARRATOR = "detail.followNarrator"
    const val SERIES = "detail.series"
    const val ENRICHMENT = "detail.enrichment"
    const val WHERE_TO_LISTEN = "detail.whereToListen"
    const val AVAILABLE_RECORDINGS = "detail.availableRecordings"
    const val YANDEX_PAYWALL = "detail.yandexPaywall"
    const val SOURCE_ATTRIBUTION = "detail.sourceAttribution"
    const val LIBROFM_SAMPLE = "detail.librofmSample"
    const val LIBROFM_BUY = "detail.librofmBuy"
    const val YANDEX_AUTH = "detail.yandexAuth"
    const val AVAILABLE_RECORDING_ROW = "detail.availableRecordingRow"
}

@Composable
fun BookDetailScreen(
    onPlayClick: (chapterId: String?, positionMs: Long?) -> Unit,
    onWhereToListen: (Book) -> Unit,
    onSeriesClick: (org.readaloud.app.domain.model.Book) -> Unit = {},
    onRecordingClick: (org.readaloud.app.domain.model.Book) -> Unit = {},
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
            val context = LocalContext.current
            Column(
                modifier = Modifier.fillMaxSize().padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = stringResource(
                        when (state.errorKind) {
                            DetailErrorKind.NETWORK -> R.string.detail_error_network
                            DetailErrorKind.AKNINGA_UNAVAILABLE -> R.string.detail_error_akniga
                            DetailErrorKind.KNIGAVUHE_UNAVAILABLE -> R.string.detail_error_knigavuhe
                            DetailErrorKind.YANDEX_BOOKS_UNAVAILABLE -> R.string.detail_error_yandex
                            DetailErrorKind.YANDEX_SESSION_EXPIRED -> R.string.detail_error_yandex_session_expired
                            DetailErrorKind.LIBROFM_UNAVAILABLE -> R.string.detail_error_libro_fm
                            DetailErrorKind.LIBROFM_SESSION_EXPIRED -> R.string.detail_error_libro_fm_session_expired
                            DetailErrorKind.LITRES_UNAVAILABLE -> R.string.detail_error_litres
                            DetailErrorKind.LITRES_SESSION_EXPIRED -> R.string.detail_error_litres_session_expired
                            else -> R.string.detail_error_generic
                        }
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag(BookDetailTags.ERROR),
                )
                Button(
                    onClick = viewModel::load,
                    modifier = Modifier.padding(top = 12.dp).testTag(BookDetailTags.RETRY),
                ) {
                    Text(stringResource(R.string.detail_retry))
                }
                // akniga failure ladder: browser fallback (plan Task 5.4)
                state.fallbackUrl?.let { url ->
                    OutlinedButton(
                        onClick = {
                            // F7.1/0.2: the last raw runCatching converted -
                            // a failed browser open degrades, cancellation is
                            // not possible in a click handler anyway.
                            org.readaloud.app.util.catching {
                                context.startActivity(
                                    android.content.Intent(
                                        android.content.Intent.ACTION_VIEW,
                                        android.net.Uri.parse(url),
                                    )
                                )
                            }
                        },
                        modifier = Modifier.padding(top = 8.dp).testTag(BookDetailTags.FALLBACK),
                    ) {
                        Text(stringResource(R.string.detail_open_in_browser))
                    }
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
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = book.author,
                                        style = MaterialTheme.typography.bodyLarge,
                                        modifier = Modifier.weight(1f),
                                    )
                                    // Phase 12: follow the author (provider-scoped).
                                    FollowToggle(
                                        isFollowed = viewModel.isFollowed(
                                            org.readaloud.app.domain.model.FollowEntityType.AUTHOR,
                                        ),
                                        onClick = {
                                            viewModel.toggleFollow(
                                                org.readaloud.app.domain.model.FollowEntityType.AUTHOR,
                                            )
                                        },
                                        testTag = BookDetailTags.FOLLOW_AUTHOR,
                                    )
                                }
                                book.narrator?.let { narrator ->
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = narrator,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.weight(1f),
                                        )
                                        FollowToggle(
                                            isFollowed = viewModel.isFollowed(
                                                org.readaloud.app.domain.model.FollowEntityType.NARRATOR,
                                            ),
                                            onClick = {
                                                viewModel.toggleFollow(
                                                    org.readaloud.app.domain.model.FollowEntityType.NARRATOR,
                                                )
                                            },
                                            testTag = BookDetailTags.FOLLOW_NARRATOR,
                                        )
                                    }
                                }
                                book.genre?.let { genre ->
                                    Text(
                                        text = genre,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                // Phase 13: the series label opens the series page
                                // when the provider exposed a series identity.
                                book.seriesName?.let { seriesName ->
                                    val position = book.seriesPosition
                                    Text(
                                        text = if (position != null) "$seriesName · $position" else seriesName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier
                                            .padding(top = 2.dp)
                                            .testTag(BookDetailTags.SERIES)
                                            .then(
                                                if (book.seriesId != null) {
                                                    Modifier.clickable { onSeriesClick(book) }
                                                } else {
                                                    Modifier
                                                },
                                            ),
                                    )
                                }
                            }
                            IconButton(
                                onClick = viewModel::toggleBookmark,
                                modifier = Modifier.testTag(BookDetailTags.BOOKMARK),
                            ) {
                                Icon(
                                    imageVector = if (state.isBookmarked) Icons.Filled.Bookmark else Icons.Filled.BookmarkBorder,
                                    contentDescription = stringResource(
                                        if (state.isBookmarked) R.string.detail_remove_bookmark else R.string.detail_add_bookmark
                                    ),
                                    tint = if (state.isBookmarked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        // LI4.4 (the playability predicate at the header):
                        // an unentitled Litres book has no chapter rows - the
                        // generic Play/Download affordances are replaced by
                        // the seam rows (trial/buy) below; Play/Resume render
                        // only when the fresh tier is entitled or a downloaded
                        // file exists (durable ownership, decision 2.5).
                        val litresHideGenericActions =
                            viewModel.source == org.readaloud.app.domain.model.BookSource.LITRES &&
                                details.litresEntitled != true
                        if (!litresHideGenericActions) Row(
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
                                    text = stringResource(
                                        if (state.resumePosition != null) R.string.detail_resume else R.string.detail_play
                                    ),
                                    modifier = Modifier.padding(start = 8.dp),
                                )
                            }
                            OutlinedButton(
                                onClick = viewModel::onDownloadAll,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag(BookDetailTags.DOWNLOAD_ALL),
                            ) {
                                Text(
                                    text = if (state.downloadedChapterIds.isEmpty()) {
                                        stringResource(R.string.detail_download)
                                    } else {
                                        stringResource(
                                            R.string.detail_download_progress,
                                            state.downloadedChapterIds.size,
                                            details.chapters.size,
                                        )
                                    }
                                )
                            }
                            // Copy-to-server appears for any book not yet on the
                            // server (public sources and downloaded books).
                            // Entitlement gate layer 1 (decision 6.3, plan Y2.4):
                            // a non-entitled Yandex book never shows the affordance.
                            if (state.serverConfigured &&
                                viewModel.source != org.readaloud.app.domain.model.BookSource.ABS_SERVER &&
                                viewModel.copyAllowed() &&
                                state.copyStatus != org.readaloud.app.domain.model.CopyStatus.COPIED
                            ) {
                                OutlinedButton(
                                    onClick = viewModel::onCopyToServer,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag(BookDetailTags.COPY_SERVER),
                                ) {
                                    Text(stringResource(R.string.detail_copy_server))
                                }
                            }
                        }

                        // F4.3: the download chain's live state - progress while
                        // running or queued, Retry and Cancel when it failed.
                        state.downloadWork?.let { work ->
                            if (work.failed) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 8.dp)
                                        .testTag(BookDetailTags.DOWNLOAD_FAILED),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = stringResource(R.string.downloads_failed),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                    TextButton(
                                        onClick = viewModel::onRetryDownload,
                                        modifier = Modifier.testTag(BookDetailTags.DOWNLOAD_RETRY),
                                    ) { Text(stringResource(R.string.downloads_retry)) }
                                    TextButton(
                                        onClick = viewModel::onCancelDownload,
                                        modifier = Modifier.testTag(BookDetailTags.DOWNLOAD_CANCEL),
                                    ) { Text(stringResource(R.string.downloads_cancel)) }
                                }
                            } else {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 8.dp)
                                        .testTag(BookDetailTags.DOWNLOAD_PROGRESS),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    LinearProgressIndicator(
                                        progress = { (work.progressPercent ?: 0) / 100f },
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = if (work.progressPercent == null) {
                                            stringResource(R.string.downloads_queued)
                                        } else {
                                            stringResource(R.string.downloads_downloading, work.progressPercent)
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                            }
                        }

                        // Source attribution + rating card (option B): the
                        // source is always shown; stars only where the source
                        // publishes a rating, listener/review counts for Yandex.
                        SourceAttributionCard(book = book)

                        // libro.fm: the merchandising rank line + bookseller
                        // reviews (LIBROFM provider design 3) - they ride the
                        // details payload, so they render at zero extra cost.
                        if (viewModel.source == org.readaloud.app.domain.model.BookSource.LIBRO_FM) {
                            state.details?.rankText?.let { rank ->
                                Text(
                                    text = rank,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 8.dp),
                                )
                            }
                            val reviews = state.details?.reviews.orEmpty()
                            if (reviews.isNotEmpty()) {
                                LibroFmReviewsBlock(reviews = reviews)
                            }
                        }

                        // Litres: the rating line + the customer-reviews
                        // section (mockup 5, decision 2.4): lazy first page
                        // on expand, cursor load-more, bounded per session.
                        if (viewModel.source == org.readaloud.app.domain.model.BookSource.LITRES) {
                            val litresDetails = state.details
                            litresDetails?.book?.reviewCount?.let { count ->
                                Text(
                                    text = stringResource(R.string.detail_litres_reviews_count, count),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(top = 8.dp),
                                )
                            }
                            if (state.litresReviews.isNotEmpty()) {
                                LitresReviewsBlock(
                                    reviews = state.litresReviews,
                                    loading = state.litresReviewsLoading,
                                    exhausted = state.litresReviewsExhausted,
                                    error = state.litresReviewsError,
                                    onLoadMore = viewModel::loadMoreLitresReviews,
                                )
                            } else if (!state.litresReviewsLoading) {
                                androidx.compose.material3.TextButton(
                                    onClick = viewModel::expandLitresReviews,
                                    modifier = Modifier.padding(top = 4.dp),
                                ) {
                                    Text(stringResource(R.string.detail_litres_reviews_expand))
                                }
                            }
                        }

                        book.description?.let { html ->
                            Text(
                                text = html.toAnnotatedString(),
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(top = 16.dp),
                            )
                        }

                        // Phase 16: enrichment with provenance, shown only when
                        // the opt-in setting produced a record. An ambiguous
                        // match says so; nothing is linked on a guess.
                        state.enrichment?.let { record ->
                            Text(
                                text = when {
                                    record.confidence == org.readaloud.app.domain.model.EnrichmentConfidence.EXACT &&
                                        record.workKey != null &&
                                        record.firstPublishYear != null -> stringResource(
                                        R.string.detail_enrichment_work,
                                        record.workKey,
                                        record.firstPublishYear,
                                        record.source,
                                    )
                                    record.confidence == org.readaloud.app.domain.model.EnrichmentConfidence.EXACT && record.workKey != null ->
                                        stringResource(
                                            R.string.detail_enrichment_work_no_year,
                                            record.workKey,
                                            record.source,
                                        )
                                    else -> stringResource(R.string.detail_enrichment_ambiguous)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .padding(top = 8.dp)
                                    .testTag(BookDetailTags.ENRICHMENT),
                            )
                        }

                        if (state.hasCachedListeningOptions) {
                            TextButton(
                                onClick = { onWhereToListen(book) },
                                modifier = Modifier.testTag(BookDetailTags.WHERE_TO_LISTEN),
                            ) {
                                Text(stringResource(R.string.detail_where_to_listen))
                            }
                        }

                        // U6 (design 6): verified same-work recordings across
                        // the enabled sources - mirrors and alternates as
                        // explicit availability options. Tapping a row selects
                        // that recording; nothing transfers between them.
                        if (state.availableRecordings.isNotEmpty()) {
                            Text(
                                text = stringResource(R.string.detail_available_recordings),
                                style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier
                                    .padding(top = 16.dp, bottom = 4.dp)
                                    .testTag(BookDetailTags.AVAILABLE_RECORDINGS),
                            )
                            state.availableRecordings.forEach { recording ->
                                val detailsLabel = buildString {
                                    (recording.languageNative ?: recording.language)
                                        ?.let { append(it).append(" · ") }
                                    if (recording.narrator != null) {
                                        append(recording.narrator).append(" · ")
                                    }
                                    recording.durationMs?.let {
                                        append(it.toChapterDurationLabel()).append(" · ")
                                    }
                                    append(
                                        stringResource(
                                            org.readaloud.app.ui.screens.search.sourceLabelRes(
                                                recording.source,
                                            ),
                                        ),
                                    )
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag(
                                            "${BookDetailTags.AVAILABLE_RECORDING_ROW}" +
                                                ".${recording.source.name}.${recording.id}",
                                        )
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable { onRecordingClick(recording) }
                                        .padding(vertical = 8.dp),
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = recording.title,
                                            style = MaterialTheme.typography.bodyMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = detailsLabel,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }

                        // The chapter-list header: libro.fm books have NO
                        // chapter rows pre-download (the manifest is 401-gated,
                        // design 2.6) - the count line renders in the seam
                        // rows instead, from BookDetails.trackCount.
                        if (viewModel.source != org.readaloud.app.domain.model.BookSource.LIBRO_FM &&
                            viewModel.source != org.readaloud.app.domain.model.BookSource.LITRES ||
                            details.chapters.isNotEmpty()
                        ) {
                            Text(
                                text = stringResource(R.string.detail_chapters_count, details.chapters.size),
                                style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier.padding(top = 16.dp, bottom = 8.dp),
                            )
                        }
                    }
                }

                items(count = details.chapters.size) { index ->
                    val chapter = details.chapters[index]
                    ChapterRow(
                        chapter = chapter,
                        isResumeChapter = state.resumePosition?.chapterId == chapter.id,
                        isDownloaded = chapter.id in state.downloadedChapterIds,
                        onClick = { onPlayClick(chapter.id, -1L) },
                        // LIBRO_FM: the download unit is the BOOK (design 3) -
                        // the per-chapter affordance is hidden; the seam's
                        // download-to-play row owns it (plan L3).
                        onDownload = if (viewModel.source == org.readaloud.app.domain.model.BookSource.LIBRO_FM) {
                            null
                        } else {
                            { viewModel.onDownloadChapter(chapter) }
                        },
                    )
                }

                // Entitlement boundary (plan Y2.4, design section 3): the
                // paywall / session-expired rows render BELOW the chapter list
                // when locked chapters exist - a designed state, not an error.
                if (viewModel.source == org.readaloud.app.domain.model.BookSource.YANDEX_BOOKS &&
                    viewModel.yandexLockedCount > 0
                ) {
                    item {
                        val authState = state.yandexAuthState
                            ?: org.readaloud.app.data.remote.yandex.YandexAuthManager.State.SignedOut
                        val context = androidx.compose.ui.platform.LocalContext.current
                        YandexPaywallRow(
                            sessionExpired = authState == org.readaloud.app.data.remote.yandex.YandexAuthManager.State.Expired,
                            shareUrl = details.book.url,
                            onSignIn = viewModel::onYandexSignIn,
                            onReSignIn = viewModel::onYandexReSignIn,
                            openExternally = { openExternalUrl(context, it) },
                        )
                    }
                }

                // Litres seam rows (mockups 1-4, LITRES_PROVIDER_DESIGN 3):
                // the SAME seam, four states - unentitled (count line +
                // trial + buy), entitled (ordinary chapters + copy), expired
                // (re-login row; downloaded chapters keep playing), DRM (no
                // inline audio at all). The trial plays as the ephemeral
                // preview - never a chapter (design 3).
                if (viewModel.source == org.readaloud.app.domain.model.BookSource.LITRES) {
                    item(key = "litres-seam") {
                        val details2 = details
                        val context = androidx.compose.ui.platform.LocalContext.current
                        val expired = details2.litresSessionExpired == true
                        val entitled = details2.litresEntitled == true
                        val isDrm = details2.litresIsDrm == true
                        when {
                            isDrm -> {
                                LitresDrmRow()
                            }
                            entitled -> Unit // ordinary chapters already render
                            else -> {
                                if (expired) {
                                    LitresExpiredRow(onSignIn = viewModel::onLitresSignIn)
                                }
                                details2.trackCount?.let { count ->
                                    Text(
                                        text = stringResource(R.string.detail_litres_chapters_count, count),
                                        style = MaterialTheme.typography.labelLarge,
                                        modifier = Modifier.padding(top = 16.dp, bottom = 8.dp),
                                    )
                                }
                                details2.trialUrl?.let { url ->
                                    LitresTrialRow(
                                        onPlay = viewModel::onPlayLitresTrial,
                                    )
                                }
                                if (details2.litresForSale != false) {
                                    details2.priceText?.let { price ->
                                        LitresBuyRow(
                                            price = price,
                                            url = details2.book.url,
                                            openExternally = { openExternalUrl(context, it) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // libro.fm seam rows (mockup option A, LIBROFM provider
                // design 3): the track-count / sample / buy rows render at
                // the SAME seam as the Yandex paywall - one zone, three
                // states. A DRM-flagged title gets no inline audio at all.
                if (viewModel.source == org.readaloud.app.domain.model.BookSource.LIBRO_FM) {
                    item(key = "librofm-seam") {
                        val context = androidx.compose.ui.platform.LocalContext.current
                        val expired = viewModel.libroFmAuthState.value ==
                            org.readaloud.app.data.remote.librofm.LibroFmAuthManager.State.Expired
                        if (expired) {
                            Text(
                                text = stringResource(R.string.detail_error_libro_fm_session_expired),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(bottom = 8.dp),
                            )
                        }
                        LibroFmSeamRows(
                            details = details,
                            onPlaySample = viewModel::onPlaySample,
                            onBuy = { url -> openExternalUrl(context, url) },
                            onDownloadBook = viewModel::onDownloadBook,
                        )
                    }
                }
                item(key = "personal_rating") {
                    org.readaloud.app.ui.screens.discovery.PersonalRatingControl(book.personalRatingKey())
                }
            }
            if (state.showDestinationSheet) {
                DestinationSheet(
                    onPicked = viewModel::onDestinationPicked,
                    onDismiss = viewModel::onSheetDismissed,
                )
            }
            // In-app OAuth WebView (plan Y2.2): the dialog hosts the REAL
            // Yandex sign-in page; the auth manager consumes the redirect.
            state.pendingAuthUrl?.let { authUrl ->
                YandexAuthDialog(
                    url = authUrl,
                    onRedirect = viewModel::onYandexRedirect,
                    onDismiss = viewModel::onYandexAuthDismissed,
                )
            }
        }
    }
}

/** Phase 12: star toggle used for author and narrator follows. */
@Composable
private fun FollowToggle(
    isFollowed: Boolean,
    onClick: () -> Unit,
    testTag: String,
) {
    IconButton(
        onClick = onClick,
        modifier = Modifier.testTag(testTag),
    ) {
        Icon(
            imageVector = if (isFollowed) Icons.Filled.Star else Icons.Outlined.StarBorder,
            contentDescription = stringResource(
                if (isFollowed) R.string.detail_unfollow else R.string.detail_follow,
            ),
            tint = if (isFollowed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ChapterRow(
    chapter: Chapter,
    isResumeChapter: Boolean,
    isDownloaded: Boolean,
    onClick: () -> Unit,
    /** Null hides the per-chapter download affordance (LIBROFM: the download
     *  unit is the BOOK - the seam's download row owns it, design 3). */
    onDownload: (() -> Unit)?,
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
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                chapter.durationMs?.let { duration ->
                    Text(
                        text = duration.toChapterDurationLabel(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (isDownloaded) {
                    Text(
                        text = stringResource(R.string.detail_downloaded),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                if (isResumeChapter) {
                    Text(
                        text = stringResource(R.string.detail_resume_here),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
        // Locked rows (Yandex plan Y2.4/R2): the lock affordance replaces the
        // download and play actions - nothing implies the audio is playable.
        if (chapter.locked) {
            Icon(
                Icons.Filled.Lock,
                contentDescription = stringResource(R.string.detail_yandex_locked),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("${BookDetailTags.DOWNLOAD_CHAPTER}.${chapter.id}.locked"),
            )
        } else {
            if (!isDownloaded && onDownload != null) {
                IconButton(
                    onClick = onDownload,
                    modifier = Modifier.testTag("${BookDetailTags.DOWNLOAD_CHAPTER}.${chapter.id}"),
                ) {
                    Icon(Icons.Filled.Download, contentDescription = stringResource(R.string.detail_download_chapter))
                }
            }
            OutlinedButton(onClick = onClick) {
                Text(stringResource(R.string.detail_play))
            }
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

/**
 * Source attribution + rating card (detail-page option B): "found in SOURCE"
 * with the source's social proof - stars + score + rating count where the
 * source publishes a rating (akniga/Knigavuhe sites, ABS server), listener
 * and review counts for Yandex (which has no star rating at all, Y0-verified).
 * Rendered between the header and the description.
 */
@Composable
private fun SourceAttributionCard(book: Book) {
    val sourceLabel = sourceLabelRes(book.source)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 14.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .testTag(BookDetailTags.SOURCE_ATTRIBUTION),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(sourceLabel),
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier
                .background(MaterialTheme.colorScheme.surface)
                .clip(RoundedCornerShape(8.dp))
                .padding(horizontal = 8.dp, vertical = 4.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.detail_found_in_source),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val meta = buildString {
                book.rating?.let { rating ->
                    append(formatRatingStars(rating))
                    append(" ").append(rating)
                    book.ratingCount?.let { append(" (").append(it).append(")") }
                }
                book.listenersCount?.let { listeners ->
                    if (isNotEmpty()) append("  ·  ")
                    append(formatCompactCount(listeners)).append(' ')
                        .append(stringResource(R.string.detail_listeners))
                }
                book.reviewCount?.let { reviews ->
                    if (isNotEmpty()) append("  ·  ").append(formatCompactCount(reviews)).append(' ')
                        .append(stringResource(R.string.detail_reviews))
                }
            }
            if (meta.isNotBlank()) {
                Text(
                    text = meta,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** 5-star glyph line for a 0..5 rating: "★★★★☆". */
private fun formatRatingStars(rating: Double): String {
    val filled = rating.coerceIn(0.0, 5.0).let { kotlin.math.round(it).toInt() }
    return "★".repeat(filled) + "☆".repeat(5 - filled)
}

/** Compact Russian-ish count: >=1000 renders as thousands ("914 тыс."). */
private fun formatCompactCount(count: Long): String =
    if (count >= 10_000) {
        val thousands = count / 1000.0
        if (thousands >= 100) "${thousands.toInt()} тыс." else "%.1f тыс.".format(thousands)
    } else {
        count.toString()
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

/**
 * The libro.fm seam rows (mockup option A, LIBROFM provider design 3):
 * rendered at the paywall seam, below the chapter area - one zone that
 * serves all three states:
 * - **unowned**: track-count line (from [BookDetails.trackCount], never
 *   `chapters.size` - design 2.6), the sample row (streams the store's own
 *   anonymous sample), and the buy row (USD price + deep link out - the app
 *   never transacts),
 * - **owned, not downloaded**: the download row arrives with L3 (the worker),
 * - **downloaded**: ordinary chapters above; the copy affordance per its
 *   own gate.
 * A DRM-flagged title renders NO sample row (design 3: no inline audio at
 * all - card + link-out only).
 */
@Composable
private fun LibroFmSeamRows(
    details: BookDetails,
    onPlaySample: () -> Unit,
    onBuy: (String) -> Unit,
    onDownloadBook: () -> Unit,
) {
    val book = details.book
    // Track-count line (decision 2.6): count from the carrier, not the rows.
    details.trackCount?.let { count ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.detail_librofm_track_count, count),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    // Sample row: only when the payload carries one AND the title is not
    // DRM-flagged (the entitlement/DRM gate, design 7 - P8).
    val sampleAllowed = details.requiresDrm != true && details.sampleUrl != null
    if (sampleAllowed) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp)
                .clip(MaterialTheme.shapes.medium)
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            TextButton(
                onClick = onPlaySample,
                modifier = Modifier.testTag(BookDetailTags.LIBROFM_SAMPLE),
            ) {
                Text(stringResource(R.string.detail_librofm_sample))
            }
            Text(
                text = stringResource(R.string.detail_librofm_sample_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
        }
    }
    // Download-to-play row (design 3, plan L3): owned + track list present +
    // nothing downloaded yet - the whole-book job (ZIP -> local files) is
    // the only path to playback (no streaming URLs).
    if (details.owned == true && details.requiresDrm != true &&
        details.chapters.isNotEmpty() && details.chapters.none { it.localPath != null }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp)
                .clip(MaterialTheme.shapes.medium)
                .background(MaterialTheme.colorScheme.primaryContainer)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.detail_librofm_download),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = stringResource(
                        R.string.detail_librofm_download_note,
                        details.chapters.size,
                        details.downloadSizeBytes?.div(1_000_000) ?: 0,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
            TextButton(onClick = onDownloadBook) {
                Text(stringResource(R.string.detail_librofm_download_action))
            }
        }
    }
    // Buy row: link-out only - the app never transacts (design 10).
    if (details.forSale == true && details.owned != true) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp)
                .clip(MaterialTheme.shapes.medium)
                .background(MaterialTheme.colorScheme.secondaryContainer)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = details.priceText
                        ?: stringResource(R.string.detail_librofm_buy),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = stringResource(R.string.detail_librofm_buy_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val url = book.url
            if (url != null) {
                TextButton(
                    onClick = { onBuy(url) },
                    modifier = Modifier.testTag(BookDetailTags.LIBROFM_BUY),
                ) {
                    Text(stringResource(R.string.detail_librofm_buy))
                }
            }
        }
    }
}

/**
 * The bookseller reviews block (LIBROFM provider design 3, investigation
 * 1.5): editorial quotes from independent bookstores - reviewer first name,
 * bookstore org, logo. Absent-state: the block does not render (0..5 per
 * title). Rendered beside the attribution card, capped at three entries so
 * the detail page stays balanced.
 */
@Composable
private fun LibroFmReviewsBlock(reviews: List<org.readaloud.app.domain.model.SourceReview>) {
    Text(
        text = stringResource(R.string.detail_librofm_reviews),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 14.dp),
    )
    reviews.take(3).forEach { review ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
                .clip(MaterialTheme.shapes.small)
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = review.reviewer,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    review.org?.let {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Text(
                text = review.text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

/**
 * The paywall row (design section 3): two actions, never an error - sign in
 * (or re-sign-in after expiry) and open the book page in Yandex Books.
 */
@Composable
private fun YandexPaywallRow(
    sessionExpired: Boolean,
    shareUrl: String?,
    onSignIn: () -> Unit,
    onReSignIn: () -> Unit,
    openExternally: (String) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 16.dp)
            .testTag(BookDetailTags.YANDEX_PAYWALL),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Button(onClick = if (sessionExpired) onReSignIn else onSignIn) {
            Text(
                stringResource(
                    if (sessionExpired) {
                        R.string.detail_yandex_session_expired
                    } else {
                        R.string.detail_yandex_sign_in
                    },
                ),
            )
        }
        shareUrl?.let { link ->
            OutlinedButton(onClick = { openExternally(link) }) {
                Text(stringResource(R.string.detail_yandex_open))
            }
        }
    }
}

private fun openExternalUrl(context: android.content.Context, url: String) {
    runCatching {
        context.startActivity(
            android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)),
        )
    }
}
// ---- Litres seam rows (LITRES_PROVIDER_DESIGN 3, mockups 1-4) ----

/** The trial row: streams the store's own anonymous fragment (the
 *  ephemeral preview; never a chapter). */
@androidx.compose.runtime.Composable
private fun LitresTrialRow(onPlay: () -> Unit) {
    androidx.compose.material3.Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 10.dp),
        colors = androidx.compose.material3.CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
        ),
        onClick = onPlay,
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "▶",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Column {
                Text(
                    text = stringResource(R.string.detail_litres_trial),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
                Text(
                    text = stringResource(R.string.detail_litres_trial_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
        }
    }
}

/** The buy row: the RUB price + "open in Litres" deep link - the app never
 *  transacts (design 2.3). */
@androidx.compose.runtime.Composable
private fun LitresBuyRow(price: String, url: String?, openExternally: (String) -> Unit) {
    androidx.compose.material3.Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 10.dp),
        colors = androidx.compose.material3.CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = price,
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = stringResource(R.string.detail_litres_buy_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            url?.let { link ->
                androidx.compose.material3.Button(onClick = { openExternally(link) }) {
                    Text(stringResource(R.string.detail_litres_buy))
                }
            }
        }
    }
}

/** The session-expired row: re-login; downloaded chapters keep playing
 *  (decision 2.5) - a designed state, never an error (review finding 4). */
@androidx.compose.runtime.Composable
private fun LitresExpiredRow(onSignIn: () -> Unit) {
    androidx.compose.material3.Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 10.dp),
        colors = androidx.compose.material3.CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
        ),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.detail_litres_expired),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
                Text(
                    text = stringResource(R.string.detail_litres_expired_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
            androidx.compose.material3.TextButton(onClick = onSignIn) {
                Text(stringResource(R.string.detail_litres_relogin))
            }
        }
    }
}

/** The DRM row: the store's own boundary - no inline audio anywhere
 *  (design 3; observed rarely, LI0 1/30 - policy, not speculation). */
@androidx.compose.runtime.Composable
private fun LitresDrmRow() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.detail_litres_drm),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}


/** The Litres customer-reviews block (mockup 5, decision 2.4): reviewer,
 *  stars, date, likes, text - cursor load-more, bounded per session. */
@androidx.compose.runtime.Composable
private fun LitresReviewsBlock(
    reviews: List<org.readaloud.app.domain.model.SourceReview>,
    loading: Boolean,
    exhausted: Boolean,
    error: Boolean,
    onLoadMore: () -> Unit,
) {
    androidx.compose.material3.Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 10.dp),
        colors = androidx.compose.material3.CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.detail_litres_reviews_title),
                style = MaterialTheme.typography.titleSmall,
            )
            reviews.forEach { review ->
                Column(modifier = Modifier.fillMaxWidth()) {
                    if (review.rating != null) {
                        Text(
                            text = "★".repeat(review.rating.coerceIn(1, 5)),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Text(
                        text = review.text,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = buildString {
                            append(review.reviewer)
                            review.likesCount?.let { append("  ·  👍 $it") }
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            when {
                loading -> Text(
                    text = stringResource(R.string.detail_litres_reviews_loading),
                    style = MaterialTheme.typography.bodySmall,
                )
                exhausted -> Unit
                error -> androidx.compose.material3.TextButton(onClick = onLoadMore) {
                    Text(stringResource(R.string.detail_litres_reviews_retry))
                }
                else -> androidx.compose.material3.TextButton(onClick = onLoadMore) {
                    Text(stringResource(R.string.detail_litres_reviews_load_more))
                }
            }
        }
    }
}
