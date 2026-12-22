package org.readaloud.app.ui.screens.discovery

import org.readaloud.app.ui.components.SeriesLink
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import org.readaloud.app.R
import org.readaloud.app.domain.model.personalRatingKey
import org.readaloud.app.domain.model.isPublished
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.OfferAction
import org.readaloud.app.ui.components.BookCover
import org.readaloud.app.ui.screens.settings.RecordingAccountDialog

/** Test tags for the shared book view (screen.control convention). */
object DiscoveryBookTags {
    const val TITLE = "discoveryBook.title"
    const val MISSING = "discoveryBook.missing"
    const val CONNECT = "discoveryBook.connect"
    const val CONNECT_CONTINUE = "discoveryBook.connectContinue"
    const val CONNECT_CANCEL = "discoveryBook.connectCancel"
    const val FIND_COPY = "discoveryBook.findCopy"
    const val RETRY_COPY = "discoveryBook.retryCopy"
    const val MANAGE_SOURCES = "discoveryBook.manageSources"
    const val SOURCE_PRIORITY = "discoveryBook.sourcePriority"
    const val OFFER_ROW = "discoveryBook.offerRow"
    const val OUTSIDE_FILTERS = "discoveryBook.outsideFilters"
    const val OFFER_ACTION = "discoveryBook.offerAction"
    const val CANDIDATE_ROW = "discoveryBook.candidateRow"
    const val EXTERNAL_LINK = "discoveryBook.externalLink"
    const val EXTERNAL_DETAILS = "discoveryBook.externalDetails"
    const val RATING_ROW = "discoveryBook.ratingRow"
}

/**
 * The shared book view (discovery design section 5): identity, best available
 * CTA per verified offer, the other offers with their narration/language,
 * scoped ratings, and — for external-only listings — the verified store
 * link-out plus UNGROUPED, unverified local candidates.
 */
@Composable
fun DiscoveryBookScreen(
    viewModel: DiscoveryBookViewModel = hiltViewModel(),
    onPlayRecording: (Book) -> Unit,
    onOpenRecording: (Book) -> Unit,
    onCheckRecording: (Book) -> Unit,
    onOpenSourcePriority: () -> Unit,
    onManageSources: () -> Unit,
) {
    val state by viewModel.state.collectAsState()
    val context = LocalContext.current

    var pendingConnection by remember { mutableStateOf<Book?>(null) }
    var confirmedConnection by remember { mutableStateOf<Book?>(null) }
    pendingConnection?.let { book ->
        AlertDialog(
            onDismissRequest = { pendingConnection = null },
            title = { Text(stringResource(R.string.discovery_book_connect)) },
            text = { Text(stringResource(R.string.discovery_book_connect_explain, book.title, sourceLabel(book.source))) },
            confirmButton = {
                Button(
                    onClick = {
                        pendingConnection = null
                        confirmedConnection = book
                    },
                    modifier = Modifier.testTag(DiscoveryBookTags.CONNECT_CONTINUE),
                ) { Text(stringResource(R.string.discovery_book_connect_continue)) }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingConnection = null },
                    modifier = Modifier.testTag(DiscoveryBookTags.CONNECT_CANCEL),
                ) { Text(stringResource(R.string.common_cancel)) }
            },
        )
    }
    confirmedConnection?.let { book ->
        RecordingAccountDialog(
            source = book.source,
            onDismiss = { confirmedConnection = null },
            onCheckAccess = {
                confirmedConnection = null
                onCheckRecording(book)
            },
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (state.missing) {
            item(key = "missing") {
                Column(
                    modifier = Modifier.fillMaxWidth().testTag(DiscoveryBookTags.MISSING),
                ) {
                    Text(stringResource(R.string.discovery_book_missing))
                    TextButton(
                        onClick = { viewModel.reload() },
                        modifier = Modifier.testTag("discoveryBook.retry"),
                    ) {
                        Text(stringResource(R.string.search_retry))
                    }
                }
            }
        } else {
            val primary = state.recordings.firstOrNull()
            item(key = "header") {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (primary != null) {
                        BookCover(
                            coverUrl = primary.coverUrl,
                            modifier = Modifier.width(76.dp).height(106.dp),
                        )
                    }
                    Column {
                        Text(
                            text = state.title,
                            style = MaterialTheme.typography.titleLarge,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag(DiscoveryBookTags.TITLE),
                        )
                        if (state.author.isNotBlank()) {
                            Text(
                                text = state.author,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        primary?.let { SeriesLink(it) }
                        state.externalListing?.let { SeriesLink(it) }
                        primary?.description?.takeIf { it.isNotBlank() }?.let { synopsis ->
                            Text(
                                text = synopsis,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            val listing = state.externalListing
            if (listing != null) {
                // The listing's published evidence (chart rows and search
                // rows alike): cover, narrator, the provider's own rating
                // with its vote count, the chart measure that placed it,
                // and the provider's own summary. Absent fields render
                // nothing — never a fabricated line.
                item(key = "external_details") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(DiscoveryBookTags.EXTERNAL_DETAILS),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            BookCover(
                                coverUrl = listing.coverUrl,
                                modifier = Modifier
                                    .width(110.dp)
                                    .height(160.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                if (!listing.narrator.isNullOrBlank()) {
                                    Text(
                                        text = stringResource(
                                            R.string.discovery_book_narrated_by,
                                            listing.narrator!!,
                                        ),
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                }
                                listing.rating?.let { rating ->
                                    org.readaloud.app.ui.components.PublishedRating(
                                        rating, listing.narrator, Modifier.testTag(DiscoveryBookTags.RATING_ROW),
                                    )
                                }
                                state.measureLabelRes?.let { res ->
                                    if (listing.rating == null) {
                                        Text(stringResource(R.string.chart_no_published_rating),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Text(
                                        text = stringResource(res),
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    Text(stringResource(if (listing.storefront == "US") R.string.chart_market_us
                                        else R.string.chart_market_gb))
                                    state.nativeChartRank?.let { rank ->
                                        Text(stringResource(R.string.chart_native_rank, rank))
                                    }
                                }
                            }
                        }
                        listing.summary?.let { summary ->
                            Text(
                                text = summary,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                item(key = "external_cta") {
                    Button(
                        onClick = {
                            context.startActivity(
                                android.content.Intent(
                                    android.content.Intent.ACTION_VIEW,
                                    android.net.Uri.parse(listing.detailUrl),
                                ),
                            )
                        },
                        modifier = Modifier.testTag(DiscoveryBookTags.EXTERNAL_LINK),
                    ) {
                        Text(stringResource(R.string.discovery_book_open_listing, listing.provider.displayName))
                    }
                }
            }

            if (state.offers.isNotEmpty()) {
                item(key = "source_controls") {
                    Row(modifier = Modifier.fillMaxWidth()) {
                        TextButton(
                            onClick = onOpenSourcePriority,
                            modifier = Modifier.weight(1f).testTag(DiscoveryBookTags.SOURCE_PRIORITY),
                        ) {
                            Text(stringResource(R.string.source_priority_title))
                        }
                        TextButton(
                            onClick = onManageSources,
                            modifier = Modifier.weight(1f).testTag(DiscoveryBookTags.MANAGE_SOURCES),
                        ) {
                            Text(stringResource(R.string.discover_manage_sources))
                        }
                    }
                }
            }
            items(state.offers, key = { "offer:${it.recording.source.name}:${it.recording.id}" }) { option ->
                val canPlay = option.offer.action == OfferAction.PLAY
                OfferRow(
                    option = option,
                    actionTag = "${DiscoveryBookTags.OFFER_ACTION}.${option.recording.source.name}.${option.recording.id}",
                    actionLabel = when {
                        !canPlay -> R.string.discovery_book_open_recording
                        option.canResume -> R.string.detail_resume
                        else -> R.string.discovery_book_play
                    },
                    onAction = {
                        if (canPlay) onPlayRecording(option.recording) else onOpenRecording(option.recording)
                    },
                    onConnect = if (!canPlay && option.recording.source in accountSources) {
                        { pendingConnection = option.recording }
                    } else null,
                )
            }

            if (state.title.isNotBlank()) {
                item(key = "find_copy") {
                    Column {
                        TextButton(
                            enabled = !state.findingCopies,
                            onClick = { viewModel.findCopies() },
                            modifier = Modifier.testTag(DiscoveryBookTags.FIND_COPY),
                        ) {
                            Text(stringResource(R.string.discovery_book_find_copy))
                        }
                        if (state.findingCopies) {
                            Text(stringResource(R.string.search_still_searching))
                        }
                        if (state.lookupFailures.isNotEmpty()) {
                            val names = state.lookupFailures.map { stringResource(org.readaloud.app.ui.screens.search.sourceLabelRes(it)) }
                            Text(stringResource(R.string.discovery_book_sources_unavailable, names.joinToString(", ")))
                            TextButton(
                                enabled = !state.findingCopies,
                                onClick = { viewModel.findCopies(retryFailed = true) },
                                modifier = Modifier.testTag(DiscoveryBookTags.RETRY_COPY),
                            ) {
                                Text(stringResource(R.string.search_retry))
                            }
                        } else if (state.lookupNeedsSources) {
                            Text(stringResource(R.string.discover_scope_note))
                            if (state.offers.isEmpty()) {
                                TextButton(onClick = onManageSources) {
                                    Text(stringResource(R.string.discover_manage_sources))
                                }
                            }
                        } else if (state.noMoreCopies) {
                            Text(stringResource(R.string.discovery_book_no_more_copies))
                        }
                    }
                }
            }

            if (state.candidates.isNotEmpty()) {
                item(key = "candidates_header") {
                    Text(
                        text = stringResource(R.string.discovery_book_candidates),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                items(state.candidates, key = { "cand:${it.source.name}:${it.id}" }) { book ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(DiscoveryBookTags.CANDIDATE_ROW),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = sourceLabel(book.source),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = "${book.title} — ${book.author}",
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        TextButton(onClick = { onOpenRecording(book) }) {
                            Text(stringResource(R.string.discovery_book_open_recording))
                        }
                    }
                }
            }

            val privateRatingKey = state.recordings.firstOrNull()?.personalRatingKey()
                ?: state.externalListing?.let { "listing:${it.provider.name}:${it.storefront}:${it.listingId}" }
            if (privateRatingKey != null) item(key = "personal_rating") { PersonalRatingControl(privateRatingKey) }

            // Ratings and charts (discovery design section 5): each
            // recording's own published rating with its vote count, labeled
            // by the contributing provider. Missing ratings render nothing —
            // never a fabricated or composite score.
            val rated = state.recordings.filter { (it.rating ?: 0.0) in 0.01..5.0 && (it.ratingCount ?: 1) > 0 }
            if (rated.isNotEmpty()) {
                item(key = "ratings_header") {
                    Text(
                        text = stringResource(R.string.discovery_book_ratings),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                items(rated, key = { "rating:${it.source.name}:${it.id}" }) { book ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(DiscoveryBookTags.RATING_ROW),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = sourceLabel(book.source),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = buildString {
                                append(String.format("★ %.1f / 5", book.rating))
                                book.ratingCount?.let { append(" · %,d".format(it)) }
                            },
                            style = MaterialTheme.typography.bodySmall,
                        )
                        book.listenersCount?.let { listeners ->
                            Text(
                                text = String.format("%,d", listeners),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OfferRow(
    option: RecordingOffer,
    actionTag: String,
    actionLabel: Int,
    onAction: () -> Unit,
    onConnect: (() -> Unit)?,
) {
    val offer = option.offer
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(DiscoveryBookTags.OFFER_ROW),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = offer.provider,
                style = MaterialTheme.typography.bodyMedium,
            )
            val meta = buildString {
                if (!offer.narrator.isNullOrBlank()) append(offer.narrator)
                if (!offer.language.isNullOrBlank()) {
                    if (isNotEmpty()) append(" · ")
                    append(offer.language)
                }
            }
            if (meta.isNotBlank()) {
                Text(
                    text = meta,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            option.recording.durationMs?.let { milliseconds ->
                val minutes = milliseconds / 60_000
                Text(
                    text = stringResource(R.string.discovery_book_duration, minutes / 60, minutes % 60),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (!option.matchesConstraints) {
                Text(
                    text = stringResource(R.string.discovery_book_outside_filters),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag(DiscoveryBookTags.OUTSIDE_FILTERS),
                )
            }
            if (offer.action == OfferAction.PREVIEW) {
                Text(
                    text = stringResource(R.string.discovery_book_preview),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        Column(horizontalAlignment = Alignment.End) {
            Button(onClick = onAction, modifier = Modifier.testTag(actionTag)) {
                Text(stringResource(actionLabel))
            }
            if (onConnect != null) {
                TextButton(
                    onClick = onConnect,
                    modifier = Modifier.testTag("${DiscoveryBookTags.CONNECT}.${option.recording.source.name}.${option.recording.id}"),
                ) {
                    Text(stringResource(R.string.discovery_book_connect))
                }
            }
        }
    }
}

internal fun sourceLabel(source: org.readaloud.app.domain.model.BookSource): String =
    when (source) {
        org.readaloud.app.domain.model.BookSource.LIBRIVOX -> "LibriVox"
        org.readaloud.app.domain.model.BookSource.INTERNET_ARCHIVE -> "Internet Archive"
        org.readaloud.app.domain.model.BookSource.AKNINGA -> "akniga.org"
        org.readaloud.app.domain.model.BookSource.KNIGAVUHE -> "Книга в Ухе"
        org.readaloud.app.domain.model.BookSource.YANDEX_BOOKS -> "Яндекс Книги"
        org.readaloud.app.domain.model.BookSource.LIBRO_FM -> "libro.fm"
        org.readaloud.app.domain.model.BookSource.LITRES -> "Литрес"
        org.readaloud.app.domain.model.BookSource.ABS_SERVER -> "Audiobookshelf"
        org.readaloud.app.domain.model.BookSource.YOUTUBE -> "YouTube"
    }

private val accountSources = setOf(BookSource.ABS_SERVER, BookSource.YANDEX_BOOKS, BookSource.LIBRO_FM, BookSource.LITRES)
