package org.readaloud.app.ui.screens.discovery

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.readaloud.app.data.local.db.dao.BookDao
import org.readaloud.app.data.local.db.dao.ChapterDao
import org.readaloud.app.data.local.db.entity.BookEntity
import org.readaloud.app.data.local.prefs.DiscoveryProfileStore
import org.readaloud.app.data.local.toDomain
import org.readaloud.app.data.repository.DetailRatingsController
import org.readaloud.app.domain.model.AccessEvidence
import org.readaloud.app.domain.model.AccessKind
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoveryAccess
import org.readaloud.app.domain.model.DiscoveryItemKey
import org.readaloud.app.domain.model.DiscoveryScope
import org.readaloud.app.domain.model.DiscoveryQuery
import org.readaloud.app.domain.model.SourceStatus
import org.readaloud.app.domain.model.RecordingConstraints
import org.readaloud.app.domain.model.ExternalListing
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.ListeningCategory
import org.readaloud.app.domain.model.Offer
import org.readaloud.app.domain.model.OfferAction
import org.readaloud.app.domain.model.WorkIdentity
import org.readaloud.app.domain.repository.ProviderObservationRepository
import org.readaloud.app.domain.repository.PlaybackRepository
import org.readaloud.app.domain.repository.DiscoveryRepository
import org.readaloud.app.util.catching
import org.readaloud.app.domain.repository.SettingsRepository
import org.readaloud.app.domain.model.AttributedRating
import org.readaloud.app.domain.model.RatingScope
import org.readaloud.app.domain.model.RatingsPresentation
import org.readaloud.app.domain.model.filterPresentationToEnabled
import org.readaloud.app.domain.model.isPublished
import org.readaloud.app.domain.model.resolveExternalMarketCode
import org.readaloud.app.data.repository.chartObservationKey
import org.readaloud.app.domain.repository.ObservationKind

/** A listening option keeps its recording identity even when providers repeat. */
data class RecordingOffer(
    val recording: Book,
    val offer: Offer,
    val matchesConstraints: Boolean,
    val category: ListeningCategory,
    val canResume: Boolean = false,
)

/** The resolved content of the shared book view (discovery design section 5). */
data class DiscoveryBookUiState(
    val key: DiscoveryItemKey? = null,
    val title: String = "",
    val author: String = "",
    /** Recordings of the verified work (raw rows; empty for external-only). */
    val recordings: List<Book> = emptyList(),
    /** Sorted offers: in-progress/local first, then full, then step-required. */
    val offers: List<RecordingOffer> = emptyList(),
    /** Unverified local candidates for an external listing (never grouped). */
    val candidates: List<Book> = emptyList(),
    /** The external listing itself (when the key is external). */
    val externalListing: ExternalListing? = null,
    /** The chart measure's localized placement label (chart rows only). */
    val measureLabelRes: Int? = null,
    val nativeChartRank: Int? = null,
    val missing: Boolean = false,
    val findingCopies: Boolean = false,
    val lookupFailures: Set<BookSource> = emptySet(),
    val noMoreCopies: Boolean = false,
    val lookupNeedsSources: Boolean = false,
    val sourceRatings: RatingsPresentation? = null,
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
    playbackRepository: PlaybackRepository,
    private val discoveryRepository: DiscoveryRepository,
    private val observations: ProviderObservationRepository,
    private val settingsRepository: SettingsRepository,
    savedStateHandle: androidx.lifecycle.SavedStateHandle,
    private val networkMonitor: org.readaloud.app.data.remote.NetworkMonitor? = null,
    private val homeAvailability: org.readaloud.app.data.repository.HomeAvailability? = null,
    private val offlineCatalogue: org.readaloud.app.data.repository.OfflineCatalogue? = null,
    private val detailRatingsController: DetailRatingsController,
    private val profileStore: DiscoveryProfileStore,
) : ViewModel() {

    private val chartMeasure = savedStateHandle.get<String>("chartMeasure")
    private val chartRank = savedStateHandle.get<Int>("chartRank")?.takeIf { it > 0 }
    private val indexOrigin = savedStateHandle.get<Boolean>("indexOrigin") == true
    private val routeKey: String = savedStateHandle.get<String>("key").orEmpty()
    private val constraints = RecordingConstraints.decode(savedStateHandle["constraints"])
    private val _state = MutableStateFlow(DiscoveryBookUiState())
    private var lookupJob: Job? = null
    private var lookupSources: Set<BookSource> = emptySet()
    private var ratingsJob: Job? = null
    private var ratingsGen = 0L
    private val startedRecordings = playbackRepository.observeAllPositions()
        .map { positions -> positions.map { it.bookSource to it.bookId }.toSet() }
        .distinctUntilChanged()
    private val finishedRecordings = playbackRepository.observeContinueListening(includeFinished = true)
        .map { items -> items.filter { it.isFinished }.map { it.book.source to it.book.id }.toSet() }
        .distinctUntilChanged()

    val state: StateFlow<DiscoveryBookUiState> =
        combine(_state, settingsRepository.settings, startedRecordings, finishedRecordings,
            networkMonitor?.isOnline ?: kotlinx.coroutines.flow.flowOf(true),
        ) { state, settings, started, finished, online ->
            val priority = settings.sourcePriority
            val enabled = DiscoveryScope.enabledSources(settings)
            val selected = state.key as? DiscoveryItemKey.ConnectedRecording
            fun Book.isEligible(): Boolean = source in enabled ||
                (source == selected?.source && id == selected.recordingId)

            val offers = state.offers.filter { it.recording.isEligible() }.map { option ->
                val key = option.recording.source to option.recording.id
                val hasStarted = key in started
                val hasFinished = key in finished
                val offer = when {
                    option.category == ListeningCategory.DOWNLOADS -> option.offer
                    !online || option.recording.offlineMetadata -> offerFor(option.recording, AccessEvidence(AccessKind.UNKNOWN, null))
                    option.recording.source == BookSource.ABS_SERVER -> offerFor(option.recording, DiscoveryAccess.classify(
                        option.recording, DiscoveryAccess.Inputs(reachableServerLibrary = settings.absUrl.isNotBlank()),
                    ))
                    else -> option.offer
                }
                option.copy(
                    offer = offer,
                    matchesConstraints = option.matchesConstraints &&
                        constraints.listening.matches(hasStarted, hasFinished),
                    canResume = hasStarted && !hasFinished,
                )
            }
            state.copy(
                recordings = state.recordings.filter { it.isEligible() },
                candidates = state.candidates.filter { it.source in enabled },
                lookupFailures = state.lookupFailures.intersect(enabled.toSet()),
                offers = offers.sortedWith(
                    compareBy(
                        { !it.matchesConstraints },
                        { offerRank(it.offer.access) },
                        { !it.canResume },
                        { priority.categories.indexOf(it.category) },
                        { priority.providersIn(it.category).indexOf(it.recording.source) },
                    ),
                ),
            )
        }.stateIn(viewModelScope, SharingStarted.Eagerly, DiscoveryBookUiState())

    init {
        viewModelScope.launch { load(parseKey(routeKey)) }
        viewModelScope.launch {
            settingsRepository.settings.map(DiscoveryScope::enabledSources).distinctUntilChanged().collect { enabled ->
                if (!enabled.containsAll(lookupSources)) lookupJob?.cancel()
            }
        }
        viewModelScope.launch {
            combine(settingsRepository.settings, profileStore.chartsEnabled) { settings, chartsEnabled ->
                Triple(DiscoveryScope.enabledSources(settings), chartsEnabled, settings.discoveryStorefront)
            }.distinctUntilChanged().collect { (enabledSources, chartsEnabled, _) ->
                val enabledProviders = enabledSources.map { it.name }.toMutableSet().apply {
                    add(ExternalProviderId.APPLE_BOOKS.name)
                    if (chartsEnabled) add(ExternalProviderId.AUDIBLE.name)
                    _state.value.externalListing?.let { add(it.provider.name) }
                }
                _state.update {
                    it.copy(
                        sourceRatings = it.sourceRatings?.let { presentation ->
                            filterPresentationToEnabled(presentation, enabledProviders)
                        },
                    )
                }
                val current = _state.value
                val selectedBook = when (val key = current.key) {
                    is DiscoveryItemKey.ConnectedRecording -> current.recordings.firstOrNull {
                        it.source == key.source && it.id == key.recordingId
                    }
                    else -> current.recordings.firstOrNull { it.source in enabledSources }
                        ?: current.recordings.firstOrNull()
                }
                restartDetailRatings(targetBook = selectedBook, targetListing = current.externalListing)
            }
        }
    }

    fun findCopies(retryFailed: Boolean = false) {
        val before = _state.value
        if (before.findingCopies || before.title.isBlank() || before.missing) return
        _state.update { it.copy(findingCopies = true, noMoreCopies = false, lookupNeedsSources = false) }
        lookupJob = viewModelScope.launch {
            val origin = (before.key as? DiscoveryItemKey.ConnectedRecording)?.source
                ?: before.recordings.firstOrNull()?.source
            val privateCopy = origin == BookSource.ABS_SERVER
            try {
                val sources = discoveryRepository.enabledSources().filter { source ->
                    (!privateCopy || source == BookSource.ABS_SERVER) &&
                        (constraints.sources.isEmpty() || source in constraints.sources) &&
                        (!retryFailed || source in before.lookupFailures)
                }
                if (sources.isEmpty()) {
                    _state.update { it.copy(lookupNeedsSources = true) }
                    return@launch
                }
                lookupSources = sources.toSet()
                val observed = before.externalListing?.let {
                    homeAvailability?.observed(it, sources)
                }.orEmpty()
                val pending = sources.filterNot(observed::containsKey)
                val results = if (pending.isEmpty()) org.readaloud.app.domain.model.DiscoveryResults() else catching {
                    discoveryRepository.findAvailability(
                        DiscoveryQuery(text = before.title, sources = pending, includeEntities = false),
                    )
                }.getOrNull()
                val rows = observed.values.flatten() + results?.let { it.rawRecordings.ifEmpty { it.books } }.orEmpty()
                val workKey = (before.key as? DiscoveryItemKey.VerifiedWork)?.workId
                    ?: before.recordings.firstOrNull()?.workKey
                val known = before.recordings.map { it.source to it.id }.toSet()
                val newRows = rows.distinctBy { it.source to it.id }
                    .filter { it.source in sources && (it.source to it.id) !in known }
                val verified = newRows.filter { workKey != null && it.workKey == workKey }
                val verifiedIds = verified.map { it.source to it.id }.toSet()
                val candidates = newRows.filter {
                    (it.source to it.id) !in verifiedIds &&
                        WorkIdentity.matches(before.title, before.author, it.title, it.author)
                }
                val failed = results?.outcomes?.filter {
                    it.status == SourceStatus.FAILED || it.status == SourceStatus.RATE_LIMITED ||
                        it.status == SourceStatus.TIMED_OUT || it.status == SourceStatus.OFFLINE
                }?.map { it.source }?.toSet() ?: pending.toSet()
                val offers = buildOffers(verified)
                _state.update {
                    it.copy(
                        recordings = it.recordings + verified,
                        offers = it.offers + offers,
                        candidates = (it.candidates + candidates).distinctBy { book -> book.source to book.id }
                            .filter { book -> (book.source to book.id) !in verifiedIds },
                        lookupFailures = (it.lookupFailures - lookupSources) + failed,
                        lookupNeedsSources = results?.scopeNote != null,
                        noMoreCopies = failed.isEmpty() && results?.scopeNote == null &&
                            verified.isEmpty() && candidates.isEmpty(),
                    )
                }
            } finally {
                lookupSources = emptySet()
                _state.update { it.copy(findingCopies = false) }
            }
        }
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
        val settings = settingsRepository.settings.first()
        restartDetailRatings(
            targetBook = recordings.firstOrNull { DiscoveryScope.isEnabled(it.source, settings) }
                ?: recordings.firstOrNull(),
        )
    }

    private suspend fun loadRecording(key: DiscoveryItemKey.ConnectedRecording) {
        val settings = settingsRepository.settings.first()
        val indexed = offlineCatalogue?.find(key.source, key.recordingId, settings)
        val book = if (indexOrigin) indexed else bookDao.getById(key.recordingId, key.source.name)?.toDomain() ?: indexed
        if (book == null) {
            _state.update { it.copy(key = key, missing = true) }
            return
        }
        val alternatives = book.workKey.takeUnless { indexOrigin }?.let { bookDao.getByWorkKey(it).map(BookEntity::toDomain) }
            .orEmpty()
            .filter { candidate -> book.source != BookSource.ABS_SERVER || candidate.source == book.source }
        val workRecordings = (listOf(book) + alternatives).distinctBy { it.source to it.id }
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
        restartDetailRatings(targetBook = book)
    }

    private suspend fun loadExternal(key: DiscoveryItemKey.ExternalListing) {
        // Search-retained listings ride the LISTING kind; chart rows (the
        // Popular lane's provider-published feeds) are retained under the
        // reserved CHART kind — resolve either, LISTING first.
        val chartObservation = chartMeasure?.let { measure ->
            observations.fresh(key.provider.name, key.storefront, ObservationKind.CHART,
                chartObservationKey(measure, key.listingId))
        }
        val observation = chartObservation ?: observations.fresh(
            key.provider.name, key.storefront, ObservationKind.LISTING, key.listingId,
        ) ?: observations.fresh(
            key.provider.name, key.storefront, ObservationKind.CHART, key.listingId,
        )
        val listing = observation?.let { decodeListing(key, it.payloadJson) }
        // The chart measure rides the PAYLOAD (the decoded listing has no
        // measure): its localized label renders on the shared view.
        val measureLabel = observation?.let {
            measureLabelOf(
                runCatching {
                    kotlinx.serialization.json.Json.decodeFromString(
                        ListingPayload.serializer(), it.payloadJson,
                    ).measure
                }.getOrNull(),
            )
        }
        // Local candidates: cached recordings whose title matches and the
        // conservative identity rule agrees. CANDIDATE evidence: they stay
        // ungrouped and unverified-labelled (design section 4).
        val candidates = listing?.let { l ->
            val enabled = DiscoveryScope.enabledSources(settingsRepository.settings.first())
            (bookDao.getByTitle(l.title).map { it.toDomain() } + homeAvailability?.candidates(l, enabled).orEmpty())
                .distinctBy { it.source to it.id }
                .filter { WorkIdentity.matches(l.title, l.author, it.title, it.author) }
        }.orEmpty()
        _state.update {
            it.copy(
                key = key,
                title = listing?.title.orEmpty(),
                author = listing?.author.orEmpty(),
                externalListing = listing,
                measureLabelRes = measureLabelOf(chartMeasure) ?: measureLabel,
                nativeChartRank = chartRank.takeIf { chartMeasure != null },
                candidates = candidates,
                offers = emptyList(),
                missing = listing == null,
            )
        }
        if (listing != null) restartDetailRatings(targetListing = listing)
    }

    private fun restartDetailRatings(
        targetBook: Book? = null,
        targetListing: ExternalListing? = null,
    ) {
        val current = _state.value
        val expectedKey = current.key ?: return
        val listing = targetListing ?: current.externalListing
        val target = targetBook ?: if (listing == null) current.recordings.firstOrNull() else null
        if (listing == null && target == null) return
        val gen = ++ratingsGen
        ratingsJob?.cancel()
        ratingsJob = viewModelScope.launch {
            val storefront = if (listing == null) {
                try {
                    val settings = settingsRepository.settings.first()
                    resolveExternalMarketCode(
                        settings.discoveryStorefront,
                        java.util.Locale.getDefault().country,
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    null
                }
            } else {
                null
            }
            val local = try {
                if (listing != null) {
                    detailRatingsController.loadLocalForExternalListing(listing)
                } else if (storefront != null) {
                    detailRatingsController.loadLocalForBook(checkNotNull(target), storefront)
                } else {
                    null
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                null
            }
            publishRatingsIfCurrent(local, gen, expectedKey)

            val liveResult = try {
                if (listing != null) {
                    detailRatingsController.refreshLiveForListing(listing)
                } else if (storefront != null) {
                    detailRatingsController.refreshLiveForBook(checkNotNull(target), storefront)
                } else {
                    null
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                null
            }
            publishRatingsIfCurrent(liveResult, gen, expectedKey)
        }
    }

    private suspend fun publishRatingsIfCurrent(
        result: RatingsPresentation?,
        gen: Long,
        expectedKey: DiscoveryItemKey,
    ) {
        if (result == null || gen != ratingsGen || _state.value.key != expectedKey) return
        kotlin.coroutines.coroutineContext.ensureActive()
        val settings = settingsRepository.settings.first()
        val chartsEnabled = profileStore.chartsEnabled.first()
        val enabledProviders = DiscoveryScope.enabledSources(settings).map { it.name }.toMutableSet().apply {
            add(ExternalProviderId.APPLE_BOOKS.name)
            if (chartsEnabled) add(ExternalProviderId.AUDIBLE.name)
            _state.value.externalListing?.let { add(it.provider.name) }
        }
        if (gen != ratingsGen || _state.value.key != expectedKey) return
        kotlin.coroutines.coroutineContext.ensureActive()
        _state.update { current ->
            if (current.key == expectedKey) {
                current.copy(sourceRatings = filterPresentationToEnabled(result, enabledProviders))
            } else {
                current
            }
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
            // Chart-row payloads carry the card's published evidence; the
            // search-retained shape leaves these null. Absent stays absent.
            narrator = payload.narrator,
            coverUrl = payload.coverUrl,
            detailUrl = payload.detailUrl,
            price = null,
            currency = null,
            rating = payload.ratingScore?.let { score ->
                AttributedRating(
                    provider = key.provider.displayName,
                    score = score,
                    scale = payload.ratingScale ?: 5.0,
                    voteCount = payload.ratingVotes,
                    scope = if (key.provider == ExternalProviderId.GOODREADS) RatingScope.WORK else RatingScope.RECORDING,
                ).takeIf(AttributedRating::isPublished)
            },
            language = null,
            series = payload.series,
            summary = payload.summary,
        )
    } catch (_: Exception) {
        null
    }

    /** The retained chart measure's localized placement label, if any. */
    internal fun measureLabelOf(payloadMeasure: String?): Int? =
        when (payloadMeasure) {
            org.readaloud.app.domain.model.PopularRanking.Measure.AUDIBLE_BESTSELLERS.name ->
                org.readaloud.app.R.string.popular_measure_audible_best
            org.readaloud.app.domain.model.PopularRanking.Measure.AUDIBLE_TOP_RATED.name ->
                org.readaloud.app.R.string.popular_measure_audible_top
            org.readaloud.app.domain.model.PopularRanking.Measure.RATING.name ->
                org.readaloud.app.R.string.source_public_list
            else -> null
        }

    @kotlinx.serialization.Serializable
    internal data class ListingPayload(
        val title: String,
        val author: String?,
        val detailUrl: String,
        // Chart-row extras (the loader's ChartListingPayload); absent on the
        // search-retained shape — an absent field stays unavailable, never
        // guessed.
        val narrator: String? = null,
        val coverUrl: String? = null,
        val series: List<org.readaloud.app.domain.model.ListingSeries> = emptyList(),
        val summary: String? = null,
        val measure: String? = null,
        val ratingScore: Double? = null,
        val ratingScale: Double? = null,
        val ratingVotes: Int? = null,
    )

    /**
     * Offer sorting (design section 5): an in-progress or locally available
     * recording first, then verified owned/included/full, then offers that
     * need another step.
     */
    internal suspend fun buildOffers(recordings: List<Book>): List<RecordingOffer> {
        val settings: AppSettings = settingsRepository.settings.first()
        return recordings.map { book ->
            val localCopy = hasCompleteLocalCopy(book)
            val inputs = DiscoveryAccess.Inputs(
                completeLocalDownload = localCopy,
                reachableServerLibrary =
                    book.source == BookSource.ABS_SERVER && settings.absUrl.isNotBlank(),
            )
            val category = when {
                localCopy -> ListeningCategory.DOWNLOADS
                book.source == BookSource.ABS_SERVER -> ListeningCategory.LIBRARY
                book.source in ListeningCategory.FREE.sources -> ListeningCategory.FREE
                book.source in ListeningCategory.SUBSCRIPTIONS.sources -> ListeningCategory.SUBSCRIPTIONS
                else -> ListeningCategory.PURCHASES
            }
            RecordingOffer(
                book,
                offerFor(book, DiscoveryAccess.classify(book, inputs)),
                constraints.matches(book),
                category,
            )
        }
    }

    private suspend fun hasCompleteLocalCopy(book: Book): Boolean {
        val chapters = chapterDao.getChapters(book.id, book.source.name)
        if (chapters.isEmpty()) return false
        return chapters.all { chapter ->
            chapter.localPath?.takeIf { it.isNotBlank() }?.let { path ->
                val file = java.io.File(path)
                file.isFile && file.length() > 0
            } == true
        }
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
        BookSource.YOUTUBE -> "YouTube"
    }
}
