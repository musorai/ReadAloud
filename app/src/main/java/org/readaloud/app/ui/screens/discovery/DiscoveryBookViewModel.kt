package org.readaloud.app.ui.screens.discovery

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.readaloud.app.data.local.db.dao.BookDao
import org.readaloud.app.data.local.db.dao.ChapterDao
import org.readaloud.app.data.local.db.entity.BookEntity
import org.readaloud.app.data.local.toDomain
import org.readaloud.app.domain.model.AccessEvidence
import org.readaloud.app.domain.model.AccessKind
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoveryAccess
import org.readaloud.app.domain.model.DiscoveryItemKey
import org.readaloud.app.domain.model.ExternalListing
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.Offer
import org.readaloud.app.domain.model.OfferAction
import org.readaloud.app.domain.model.WorkIdentity
import org.readaloud.app.domain.repository.ProviderObservationRepository
import org.readaloud.app.domain.repository.SettingsRepository
import org.readaloud.app.domain.repository.ObservationKind

/** The resolved content of the shared book view (discovery design section 5). */
data class DiscoveryBookUiState(
    val key: DiscoveryItemKey? = null,
    val title: String = "",
    val author: String = "",
    /** Recordings of the verified work (raw rows; empty for external-only). */
    val recordings: List<Book> = emptyList(),
    /** Sorted offers: in-progress/local first, then full, then step-required. */
    val offers: List<Offer> = emptyList(),
    /** Unverified local candidates for an external listing (never grouped). */
    val candidates: List<Book> = emptyList(),
    /** The external listing itself (when the key is external). */
    val externalListing: ExternalListing? = null,
    val missing: Boolean = false,
)

/**
 * The shared book view (discovery design section 5): restores a typed
 * identity from LOCAL metadata — the verified work's cached recordings, or
 * the external listing's retained observation plus local candidates. No
 * network fetch happens here; a lookup miss is a retryable empty state.
 */
@HiltViewModel
class DiscoveryBookViewModel @Inject constructor(
    private val bookDao: BookDao,
    private val chapterDao: ChapterDao,
    private val observations: ProviderObservationRepository,
    private val settingsRepository: SettingsRepository,
    savedStateHandle: androidx.lifecycle.SavedStateHandle,
) : ViewModel() {

    private val _state = MutableStateFlow(DiscoveryBookUiState())
    val state: StateFlow<DiscoveryBookUiState> = _state.asStateFlow()

    private val routeKey: String = savedStateHandle.get<String>("key").orEmpty()

    init {
        viewModelScope.launch { load(parseKey(routeKey)) }
    }

    /** Retryable miss recovery (design section 5: a lookup miss is retryable). */
    fun reload() {
        viewModelScope.launch { load(parseKey(routeKey)) }
    }

    /** Parses the encoded route key; null on a malformed route (missing state). */
    internal fun parseKey(raw: String): DiscoveryItemKey? {
        val parts = raw.split(":")
        return when {
            parts.size >= 3 && parts[0] == "work" ->
                DiscoveryItemKey.VerifiedWork(namespace = parts[1], workId = parts.drop(2).joinToString(":"))
            parts.size >= 3 && parts[0] == "rec" ->
                BookSource.entries.firstOrNull { it.name == parts[1] }?.let {
                    DiscoveryItemKey.ConnectedRecording(it, parts.drop(2).joinToString(":"))
                }
            parts.size >= 4 && parts[0] == "ext" ->
                ExternalProviderId.fromStored(parts[1])?.let {
                    DiscoveryItemKey.ExternalListing(it, parts[2], parts.drop(3).joinToString(":"))
                }
            else -> null
        }
    }

    internal suspend fun load(key: DiscoveryItemKey?) {
        if (key == null) {
            _state.update { it.copy(missing = true) }
            return
        }
        when (key) {
            is DiscoveryItemKey.VerifiedWork -> loadWork(key)
            is DiscoveryItemKey.ConnectedRecording -> loadRecording(key)
            is DiscoveryItemKey.ExternalListing -> loadExternal(key)
        }
    }

    private suspend fun loadWork(key: DiscoveryItemKey.VerifiedWork) {
        val entities = bookDao.getByWorkKey(key.workId)
        if (entities.isEmpty()) {
            _state.update { it.copy(key = key, missing = true) }
            return
        }
        val recordings = entities.map { it.toDomain() }
        _state.update {
            it.copy(
                key = key,
                title = recordings.first().title,
                author = recordings.first().author,
                recordings = recordings,
                offers = buildOffers(recordings),
                missing = false,
            )
        }
    }

    private suspend fun loadRecording(key: DiscoveryItemKey.ConnectedRecording) {
        val entity = bookDao.getById(key.recordingId, key.source.name)
        if (entity == null) {
            _state.update { it.copy(key = key, missing = true) }
            return
        }
        val book = entity.toDomain()
        val workRecordings = book.workKey?.let { bookDao.getByWorkKey(it).map { e -> e.toDomain() } }
            .orEmpty().ifEmpty { listOf(book) }
        _state.update {
            it.copy(
                key = key,
                title = book.title,
                author = book.author,
                recordings = workRecordings,
                offers = buildOffers(workRecordings),
                missing = false,
            )
        }
    }

    private suspend fun loadExternal(key: DiscoveryItemKey.ExternalListing) {
        val observation = observations.fresh(
            key.provider.name, key.storefront, ObservationKind.LISTING, key.listingId,
        )
        val listing = observation?.let { decodeListing(key, it.payloadJson) }
        // Local candidates: cached recordings whose title matches and the
        // conservative identity rule agrees. CANDIDATE evidence: they stay
        // ungrouped and unverified-labelled (design section 4).
        val candidates = listing?.let { l ->
            bookDao.getByTitle(l.title)
                .map { it.toDomain() }
                .filter { WorkIdentity.matches(l.title, l.author, it.title, it.author) }
        }.orEmpty()
        _state.update {
            it.copy(
                key = key,
                title = listing?.title.orEmpty(),
                author = listing?.author.orEmpty(),
                externalListing = listing,
                candidates = candidates,
                offers = emptyList(),
                missing = listing == null,
            )
        }
    }

    private suspend fun decodeListing(
        key: DiscoveryItemKey.ExternalListing,
        payloadJson: String,
    ): ExternalListing? = try {
        val payload = kotlinx.serialization.json.Json.decodeFromString(
            ListingPayload.serializer(), payloadJson,
        )
        ExternalListing(
            provider = key.provider,
            storefront = key.storefront,
            listingId = key.listingId,
            title = payload.title,
            author = payload.author,
            narrator = null,
            coverUrl = null,
            detailUrl = payload.detailUrl,
            price = null,
            currency = null,
            rating = null,
            language = null,
        )
    } catch (_: Exception) {
        null
    }

    @kotlinx.serialization.Serializable
    internal data class ListingPayload(val title: String, val author: String?, val detailUrl: String)

    /**
     * Offer sorting (design section 5): an in-progress or locally available
     * recording first, then verified owned/included/full, then offers that
     * need another step.
     */
    internal suspend fun buildOffers(recordings: List<Book>): List<Offer> {
        val settings: AppSettings = settingsRepository.settings.first()
        return recordings.map { book ->
            val inputs = DiscoveryAccess.Inputs(
                completeLocalDownload = hasCompleteLocalCopy(book),
                reachableServerLibrary =
                    book.source == BookSource.ABS_SERVER && settings.absUrl.isNotBlank(),
            )
            val access = DiscoveryAccess.classify(book, inputs)
            offerFor(book, access)
        }.sortedWith(
            compareBy(
                { offerRank(it.access) },
                { it.provider },
            ),
        )
    }

    private suspend fun hasCompleteLocalCopy(book: Book): Boolean {
        val chapters = chapterDao.getChapters(book.id, book.source.name)
        if (chapters.isEmpty()) return false
        return chapters.all { !it.localPath.isNullOrBlank() }
    }

    private fun offerFor(book: Book, access: AccessEvidence): Offer {
        val action = when (access.kind) {
            AccessKind.FULL -> OfferAction.PLAY
            AccessKind.PREVIEW -> OfferAction.PREVIEW
            else -> OfferAction.OPEN_LISTING
        }
        return Offer(
            provider = sourceLabel(book.source), providerId = book.source.name, external = false,
            action = action, access = access, language = book.language, narrator = book.narrator,
        )
    }

    private fun offerRank(access: AccessEvidence): Int = when (access.kind) {
        AccessKind.FULL -> 0
        AccessKind.PREVIEW -> 1
        AccessKind.UNKNOWN -> 2
        AccessKind.UNAVAILABLE -> 3
    }

    private fun sourceLabel(source: BookSource): String = when (source) {
        BookSource.LIBRIVOX -> "LibriVox"
        BookSource.INTERNET_ARCHIVE -> "Internet Archive"
        BookSource.AKNINGA -> "akniga.org"
        BookSource.KNIGAVUHE -> "Книга в Ухе"
        BookSource.YANDEX_BOOKS -> "Яндекс Книги"
        BookSource.LIBRO_FM -> "libro.fm"
        BookSource.LITRES -> "Литрес"
        BookSource.ABS_SERVER -> "Audiobookshelf"
    }
}
