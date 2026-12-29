package org.readaloud.app.ui.screens.detail

import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch
import org.readaloud.app.data.local.db.dao.ChapterDao
import org.readaloud.app.data.local.prefs.DiscoveryProfileStore
import org.readaloud.app.data.repository.DetailRatingsController
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoveryScope
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.Follow
import org.readaloud.app.domain.model.FollowEntityType
import org.readaloud.app.domain.model.RatingsPresentation
import org.readaloud.app.domain.model.filterPresentationToEnabled
import org.readaloud.app.domain.model.resolveExternalMarketCode
import org.readaloud.app.domain.model.Chapter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.readaloud.app.data.local.toDomain
import org.readaloud.app.data.remote.librofm.LibroFmAuthManager
import org.readaloud.app.domain.model.PlaybackPosition
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.domain.repository.DownloadRepository
import org.readaloud.app.domain.repository.PlaybackRepository
import org.readaloud.app.service.sendPlayPreview
import org.readaloud.app.util.catching
import javax.inject.Inject

enum class SampleState { Idle, Loading, Playing, Paused, Failed }

enum class DetailStatus { Loading, Success, Error }

/** Error kinds mapped to localized strings in the UI. */
enum class DetailErrorKind { NETWORK, GENERIC, AKNINGA_UNAVAILABLE, KNIGAVUHE_UNAVAILABLE, YANDEX_BOOKS_UNAVAILABLE, YANDEX_SESSION_EXPIRED, LIBROFM_UNAVAILABLE, LIBROFM_SESSION_EXPIRED, LITRES_UNAVAILABLE, LITRES_SESSION_EXPIRED, YOUTUBE_UNAVAILABLE }

data class BookDetailUiState(
    val status: DetailStatus = DetailStatus.Loading,
    val details: BookDetails? = null,
    val audio: DetailAudio = DetailAudio(),
    val sample: SampleState = SampleState.Idle,
    val checkingDownload: Boolean = false,
    val downloadUnavailable: Boolean = false,
    val hasCachedListeningOptions: Boolean = false,
    val isBookmarked: Boolean = false,
    val resumePosition: PlaybackPosition? = null,
    val downloadedChapterIds: Set<String> = emptySet(),
    val errorKind: DetailErrorKind? = null,
    /** akniga fallback: open the book page in a browser when the token flow fails. */
    val fallbackUrl: String? = null,
    /** A server URL is configured; copy-to-server becomes available. */
    val serverConfigured: Boolean = false,
    /** Separate opt-in setting for YouTube -> ABS copies (default false). */
    val youtubeCopyToServerEnabled: Boolean = false,
    /** LI6 (LITRES_PROVIDER_DESIGN 3, decision 2.4): the customer-reviews
     *  section - lazy first page on expand, cursor load-more, bounded at
     *  5 pages per session (review finding 7: a real seam, not a wish). */
    val litresReviews: List<org.readaloud.app.domain.model.SourceReview> = emptyList(),
    val litresReviewsLoading: Boolean = false,
    val litresReviewsExhausted: Boolean = false,
    val litresReviewsError: Boolean = false,
    val showDestinationSheet: Boolean = false,
    /** Copy state of this book on the server, null when never copied. */
    val copyStatus: org.readaloud.app.domain.model.CopyStatus? = null,
    /**
     * Live WorkManager state of THIS book's download (F4.3, A31): progress
     * while running, Retry/Cancel when failed, null when nothing is in flight.
     */
    val downloadWork: org.readaloud.app.domain.model.DownloadWorkUi? = null,
    /** Followed entities for this book's provider, keyed "TYPE" (AUTHOR/NARRATOR). */
    val followedKinds: Set<String> = emptySet(),
    /** Opt-in enrichment result with provenance; null when off/absent/failed. */
    val enrichment: org.readaloud.app.domain.model.EnrichmentRecord? = null,
    /**
     * U6 (design 6): other recordings of the SAME verified work across the
     * enabled sources - availability options for mirrors and alternates.
     * Grouping happens only on the verified enrichment workKey; same
     * title/author alone never links. Empty when nothing verified exists.
     */
    val availableRecordings: List<org.readaloud.app.domain.model.Book> = emptyList(),
    /** Yandex sign-in flow: the URL of the WebView dialog while open, null closed. */
    val pendingAuthUrl: String? = null,
    /** Yandex session state; null for every other source (plan Y2.4). */
    val yandexAuthState: org.readaloud.app.data.remote.yandex.YandexAuthManager.State? = null,
    val sourceRatings: RatingsPresentation? = null,
)

internal fun detailSourceFromStored(value: String?): BookSource? =
    value?.let { BookSource.fromStoredOrNull(it) }

internal fun previewMediaIdOrNull(source: BookSource, bookId: String): String? = when (source) {
    BookSource.LIBRO_FM -> "librofm-preview-$bookId"
    BookSource.LITRES -> "litres-preview-$bookId"
    BookSource.LIBRIVOX,
    BookSource.AKNINGA,
    BookSource.ABS_SERVER,
    BookSource.INTERNET_ARCHIVE,
    BookSource.KNIGAVUHE,
    BookSource.YANDEX_BOOKS,
    BookSource.YOUTUBE,
    -> null
}

/** Stars only the book's own canonical identities, never a same-name follow. */
internal fun followedKindsFor(book: Book?, follows: List<Follow>): Set<String> {
    if (book == null) return emptySet()
    return follows.filter { follow ->
        follow.source == book.source && when (follow.type) {
            FollowEntityType.AUTHOR -> book.author.isNotBlank() && follow.externalId == book.author
            FollowEntityType.NARRATOR -> !book.narrator.isNullOrBlank() && follow.externalId == book.narrator
            else -> false
        }
    }.mapTo(mutableSetOf()) { it.type.name }
}

@HiltViewModel
class BookDetailViewModel @Inject constructor(
    private val bookRepository: BookRepository,
    private val playbackRepository: PlaybackRepository,
    private val downloadRepository: DownloadRepository,
    private val chapterDao: ChapterDao,
    private val settingsRepository: org.readaloud.app.domain.repository.SettingsRepository,
    private val serverCopyRepository: org.readaloud.app.domain.repository.ServerCopyRepository,
    private val followRepository: org.readaloud.app.domain.repository.FollowRepository,
    private val enrichmentRepository: org.readaloud.app.domain.repository.EnrichmentRepository,
    private val discoveryRepository: org.readaloud.app.domain.repository.DiscoveryRepository,
    private val bookDao: org.readaloud.app.data.local.db.dao.BookDao,
    private val yandexAuthManager: org.readaloud.app.data.remote.yandex.YandexAuthManager,
    private val libroFmAuthManager: org.readaloud.app.data.remote.librofm.LibroFmAuthManager,
    private val litresAuthManager: org.readaloud.app.data.remote.litres.LitresAuthManager,
    private val litresRepository: org.readaloud.app.data.repository.LitresBookRepository,
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
    savedStateHandle: SavedStateHandle,
    private val detailRatingsController: DetailRatingsController,
    private val profileStore: DiscoveryProfileStore,
) : ViewModel() {

    val bookId: String = savedStateHandle["bookId"] ?: error("bookId argument missing")
    val source: BookSource = detailSourceFromStored(savedStateHandle["source"])
        ?: error("Unknown book detail source")

    private val checkAccessOnly: Boolean = savedStateHandle["checkAccess"] ?: false

    private val _uiState = MutableStateFlow(BookDetailUiState())
    val uiState: StateFlow<BookDetailUiState> = _uiState.asStateFlow()
    private var ratingsJob: Job? = null
    private var ratingsGen = 0L

    init {
        viewModelScope.launch {
            // Restore the Yandex session BEFORE the first load so the detail
            // fetch already carries the credential (plan Y2.3).
            if (source == BookSource.YANDEX_BOOKS) yandexAuthManager.restore()
            load()
            if (source == BookSource.YANDEX_BOOKS) {
                yandexAuthManager.state.collect { state ->
                    _uiState.update { it.copy(yandexAuthState = state) }
                }
            }
        }
        // F2.6 (H4): the Resume affordance reflects the LATEST position -
        // a DAO-backed Flow, so returning from the player shows where
        // playback actually got to, not the position of screen entry.
        viewModelScope.launch {
            playbackRepository.observePosition(bookId, source).collect { position ->
                _uiState.update { it.copy(resumePosition = position) }
            }
        }
        viewModelScope.launch {
            bookRepository.getBookmarks().collect { bookmarks ->
                _uiState.update {
                    it.copy(isBookmarked = bookmarks.any { b -> b.id == bookId && b.source == source })
                }
            }
        }
        // Libro.fm observes whole-book publication after loading the manifest.
        if (source != BookSource.LIBRO_FM) viewModelScope.launch {
            chapterDao.observeChapters(bookId, source.name).collect { entities ->
                _uiState.update {
                    it.copy(downloadedChapterIds = entities.filter { e -> e.isDownloaded }.map { e -> e.id }.toSet())
                }
            }
        }
        // F4.3: the download chain's live state, by the per-book tag that
        // includes the source (progress, failed with Retry, Cancel).
        viewModelScope.launch {
            downloadRepository.observeActiveDownloadWork().collect { works ->
                _uiState.update {
                    it.copy(downloadWork = works.firstOrNull { w -> w.bookId == bookId && w.source == source })
                }
            }
        }
        viewModelScope.launch {
            settingsRepository.settings.collect { settings ->
                _uiState.update {
                    it.copy(
                        serverConfigured = settings.absUrl.isNotBlank(),
                        youtubeCopyToServerEnabled = settings.youtubeCopyToServerEnabled,
                    )
                }
            }
        }
        viewModelScope.launch {
            combine(settingsRepository.settings, profileStore.chartsEnabled) { settings, chartsEnabled ->
                Triple(DiscoveryScope.enabledSources(settings), chartsEnabled, settings.discoveryStorefront)
            }.distinctUntilChanged().collect { (enabledSources, chartsEnabled, _) ->
                val enabledProviders = enabledSources.map { it.name }.toMutableSet().apply {
                    add(ExternalProviderId.APPLE_BOOKS.name)
                    if (chartsEnabled) add(ExternalProviderId.AUDIBLE.name)
                }
                _uiState.update {
                    it.copy(
                        sourceRatings = it.sourceRatings?.let { presentation ->
                            filterPresentationToEnabled(presentation, enabledProviders)
                        },
                    )
                }
                restartRatingsForCurrentBook()
            }
        }
        viewModelScope.launch {
            serverCopyRepository.observeCopies().collect { copies ->
                _uiState.update { it.copy(copyStatus = copies.firstOrNull { c -> c.bookKey == bookKey }?.status) }
            }
        }
        // Phase 12: which follow kinds (author/narrator of this book) are active.
        viewModelScope.launch {
            combine(
                followRepository.observeFollows(),
                _uiState.map { it.details?.book }.distinctUntilChanged(),
            ) { follows, book -> followedKindsFor(book, follows) }
                .collect { followedKinds ->
                    _uiState.update { it.copy(followedKinds = followedKinds) }
                }
        }
    }

    private companion object {
        /** The request-volume bound (plan LI2 design 11): 5 pages/session. */
        const val REVIEWS_PAGE_BUDGET = 5
    }

    /**
     * Toggle the follow for this book's author or narrator. The external id is
     * the display name within this provider: provider-scoped, so no cross-source
     * merge is possible. Entity pages (later phases) replace provisional name
     * keys with provider ids where the catalogue exposes them.
     */
    fun toggleFollow(kind: org.readaloud.app.domain.model.FollowEntityType) {
        val book = _uiState.value.details?.book ?: return
        val displayName = when (kind) {
            org.readaloud.app.domain.model.FollowEntityType.AUTHOR -> book.author
            org.readaloud.app.domain.model.FollowEntityType.NARRATOR -> book.narrator ?: return
            else -> return
        }
        if (displayName.isBlank()) return
        val followed = kind.name in _uiState.value.followedKinds
        viewModelScope.launch {
            if (followed) {
                followRepository.unfollow(kind, source, displayName)
            } else {
                followRepository.follow(kind, source, displayName, displayName)
            }
        }
    }

    fun isFollowed(kind: org.readaloud.app.domain.model.FollowEntityType): Boolean =
        kind.name in _uiState.value.followedKinds

    private val bookKey: String get() = "${source.name}:$bookId"

    // --- Yandex entitlement helpers (plan Y2.4; design section 3 contract) ---

    /** The libro.fm auth state (design 3: the seam renders the expired row
     *  for this source; the anonymous/sample tier is unaffected). */
    val libroFmAuthState: kotlinx.coroutines.flow.StateFlow<org.readaloud.app.data.remote.librofm.LibroFmAuthManager.State>
        get() = libroFmAuthManager.state

    val litresAuthState: kotlinx.coroutines.flow.StateFlow<org.readaloud.app.data.remote.litres.LitresAuthManager.State>
        get() = litresAuthManager.state

    /** True for a Yandex book whose session is signed in and every chapter is fully playable. */
    val yandexEntitled: Boolean
        get() {
            if (source != BookSource.YANDEX_BOOKS) return false
            if (_uiState.value.yandexAuthState != org.readaloud.app.data.remote.yandex.YandexAuthManager.State.SignedIn) {
                return false
            }
            val chapters = _uiState.value.details?.chapters ?: return false
            return chapters.isNotEmpty() && chapters.none { it.locked || it.fullDurationMs != null }
        }

    private var previewController: MediaController? = null
    private val previewId get() = previewMediaIdOrNull(source, bookId)

    private fun setSample(sample: SampleState) {
        _uiState.update { it.copy(sample = sample) }
    }

    // A preview is intentionally outside the full-book player and Continue listening.
    // Follow this exact media item so another book cannot operate our controls.
    private val previewListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (player.currentMediaItem?.mediaId != previewId) {
                if (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)) setSample(SampleState.Idle)
                return
            }
            setSample(when {
                player.playerError != null -> SampleState.Failed
                player.playbackState == Player.STATE_ENDED -> SampleState.Idle
                !player.playWhenReady -> SampleState.Paused
                player.isPlaying -> SampleState.Playing
                else -> SampleState.Loading
            })
        }
    }

    fun onPlaySample() {
        val url = _uiState.value.audio.sampleUrl ?: return
        togglePreview(url)
    }

    fun onPlayLitresTrial() {
        val details = _uiState.value.details ?: return
        if (details.litresIsDrm == true) return
        togglePreview(details.trialUrl ?: return)
    }

    private fun togglePreview(url: String) {
        val mediaId = previewId ?: return
        val state = _uiState.value
        val book = state.details?.book ?: return
        if (state.sample == SampleState.Loading) return
        val controller = previewController
        if (controller?.isConnected == true && controller.currentMediaItem?.mediaId == mediaId) {
            when (state.sample) {
                SampleState.Playing -> return controller.pause()
                SampleState.Paused -> return controller.play()
                else -> Unit
            }
        }
        setSample(SampleState.Loading)
        viewModelScope.launch {
            val accepted = catching {
                val c = controller?.takeIf { it.isConnected } ?: run {
                    controller?.release()
                    val token = androidx.media3.session.SessionToken(
                        context,
                        android.content.ComponentName(context, org.readaloud.app.service.PlaybackService::class.java),
                    )
                    MediaController.Builder(context, token)
                        .setListener(object : MediaController.Listener {
                            override fun onDisconnected(controller: MediaController) {
                                if (previewController === controller && _uiState.value.sample != SampleState.Idle) {
                                    setSample(SampleState.Failed)
                                }
                            }
                        }).buildAsync().await().also {
                            previewController = it
                            it.addListener(previewListener)
                        }
                }
                c.sendPlayPreview(
                    title = book.title, author = book.author, url = url,
                    artworkUrl = book.coverUrl, source = source.name, bookId = bookId,
                    mediaId = mediaId,
                    label = context.getString(if (source == BookSource.LITRES) {
                        org.readaloud.app.R.string.detail_litres_trial
                    } else org.readaloud.app.R.string.detail_librofm_sample),
                )
            }.getOrDefault(false)
            if (!accepted) setSample(SampleState.Failed)
        }
    }

    /** The Litres re-login action (mockup 3): opens the WebView dialog. */
    fun onLitresSignIn() {
        litresAuthManager.beginSignIn()
    }

    /** The Litres dialog dismissal (cancelled sign-in). */
    fun onLitresSignInCancelled() {
        litresAuthManager.cancelSignIn()
    }

    // ---- LI6: the reviews section (cursor-paginated; the concrete
    // repository seam injected beside the generic one - review finding 18) ----

    private var litresReviewsCursor: String? = null
    private var litresReviewsPagesLoaded = 0

    /** First expand: fetch page 1 (10 reviews). */
    fun expandLitresReviews() {
        if (source != BookSource.LITRES) return
        if (_uiState.value.litresReviews.isNotEmpty() || _uiState.value.litresReviewsLoading) return
        loadLitresReviewsPage(afterCursor = null, replace = true)
    }

    /** "Load more": follows the cursor verbatim; bounded at 5 pages/session. */
    fun loadMoreLitresReviews() {
        if (source != BookSource.LITRES) return
        val state = _uiState.value
        if (state.litresReviewsLoading || state.litresReviewsExhausted) return
        if (litresReviewsPagesLoaded >= REVIEWS_PAGE_BUDGET) {
            _uiState.update { it.copy(litresReviewsExhausted = true) }
            return
        }
        loadLitresReviewsPage(afterCursor = litresReviewsCursor, replace = false)
    }

    private fun loadLitresReviewsPage(afterCursor: String?, replace: Boolean) {
        _uiState.update { it.copy(litresReviewsLoading = true, litresReviewsError = false) }
        viewModelScope.launch {
            val outcome = catching {
                litresRepository.reviewsPage(bookId, afterCursor)
            }
            outcome.onSuccess { (reviews, nextCursor) ->
                litresReviewsCursor = nextCursor
                litresReviewsPagesLoaded++
                _uiState.update { s ->
                    s.copy(
                        litresReviews = if (replace) reviews else s.litresReviews + reviews,
                        litresReviewsLoading = false,
                        litresReviewsExhausted = nextCursor == null,
                    )
                }
            }.onFailure {
                _uiState.update { s ->
                    s.copy(litresReviewsLoading = false, litresReviewsError = true)
                }
            }
        }
    }

    override fun onCleared() {
        previewController?.let {
            it.removeListener(previewListener)
            if (it.isConnected && it.currentMediaItem?.mediaId == previewId) it.pause()
            it.release()
        }
        previewController = null
        super.onCleared()
    }

    /** Locked chapter rows: the entitlement boundary the paywall UI renders. */
    val yandexLockedCount: Int
        get() = if (source == BookSource.YANDEX_BOOKS) {
            _uiState.value.details?.chapters?.count { it.locked } ?: 0
        } else 0

    /**
     * Copy-to-server gate - THE single choke point all four layers consult
     * (detail button, remembered SERVER/BOTH resolver, enqueueCopy's
     * re-check, worker assert): entitled Yandex books (decision 6.3), and
     * OWNED + DOWNLOADED non-DRM libro.fm books with a live session (design
     * 2.3/7, plan L3.6 - the L1.5 default-deny relaxed). The playability
     * predicate proves the local audio exists for every visible chapter.
     */
    fun copyAllowed(): Boolean = when (source) {
        BookSource.YANDEX_BOOKS -> yandexEntitled
        BookSource.LIBRO_FM -> libroFmCopyAllowed()
        // LITRES default-deny (plan LI1.6): no entitled surface exists yet -
        // LI5.4 relaxes this to the currently-entitled gate (decision 2.3).
        // The deny must exist from the first Litres commit: the generic
        // `else -> true` would expose copy on the anonymous tier.
        BookSource.LITRES -> false
        // Separate opt-in setting (default OFF); never the permissive `else -> true`.
        BookSource.YOUTUBE -> _uiState.value.youtubeCopyToServerEnabled &&
            (_uiState.value.details?.chapters?.isNotEmpty() == true)
        else -> true
    }

    fun libroFmCopyAllowed(): Boolean {
        val details = _uiState.value.details ?: return false
        if (details.requiresDrm == true || details.owned != true) return false
        if (libroFmAuthManager.state.value != org.readaloud.app.data.remote.librofm.LibroFmAuthManager.State.SignedIn) {
            return false
        }
        val chapters = details.chapters
        return chapters.isNotEmpty() && chapters.all { org.readaloud.app.data.remote.librofm.LibroFmPlayback.isPlayable(it) }
    }

    fun onYandexSignIn() {
        val url = yandexAuthManager.buildAuthorizeUrl()
        _uiState.update { it.copy(pendingAuthUrl = url) }
    }

    fun onYandexRedirect(url: String) {
        viewModelScope.launch {
            if (yandexAuthManager.handleRedirect(url)) {
                _uiState.update { it.copy(pendingAuthUrl = null) }
                // Reload with the credential: the entitlement (and tier) change.
                load()
            }
        }
    }

    fun onYandexAuthDismissed() {
        _uiState.update { it.copy(pendingAuthUrl = null) }
    }

    fun onYandexSignOut() {
        viewModelScope.launch { yandexAuthManager.signOut() }
    }

    fun onYandexReSignIn() {
        // Session-expired ladder: a fresh authorize flow re-runs the capture.
        onYandexSignIn()
    }

    fun onDownloadAll() {
        val state = _uiState.value
        val details = state.details ?: return
        if (!state.audio.canDownload || state.checkingDownload || state.downloadWork != null) return
        if (source == BookSource.LIBRO_FM) {
            downloadLibroFm()
            return
        }
        viewModelScope.launch {
            val settings = settingsRepository.settings.first()
            when (resolveDownloadAction(
                sourceIsServer = source == BookSource.ABS_SERVER,
                serverConfigured = settings.absUrl.isNotBlank(),
                destination = settings.downloadDestination,
                remember = settings.rememberDownloadDestination,
            )) {
                DestinationAction.DEVICE -> downloadToDevice(details)
                // Destination-resolver gate (decision 6.3, plan Y2.4 layer 2):
                // a non-entitled Yandex book's remembered SERVER/BOTH never
                // routes the copy to the server - it degrades to device-only.
                DestinationAction.SERVER ->
                    if (copyAllowed()) enqueueCopy(keepLocal = false) else downloadToDevice(details)
                DestinationAction.BOTH -> downloadToDevice(details, copyAfter = copyAllowed())
                DestinationAction.SHEET -> _uiState.update { it.copy(showDestinationSheet = true) }
            }
        }
    }

    fun onDestinationPicked(
        destination: org.readaloud.app.domain.model.DownloadDestination,
        remember: Boolean,
    ) {
        val details = _uiState.value.details ?: return
        _uiState.update { it.copy(showDestinationSheet = false) }
        viewModelScope.launch {
            if (remember) {
                settingsRepository.setRememberDownloadDestination(true)
                settingsRepository.setDownloadDestination(destination)
            }
            applyDestination(destination, details, remember = false)
        }
    }

    private suspend fun applyDestination(
        destination: org.readaloud.app.domain.model.DownloadDestination,
        details: BookDetails,
        remember: Boolean,
    ) {
        when (destination) {
            org.readaloud.app.domain.model.DownloadDestination.DEVICE -> downloadToDevice(details)
            org.readaloud.app.domain.model.DownloadDestination.SERVER -> enqueueCopy(keepLocal = false)
            org.readaloud.app.domain.model.DownloadDestination.BOTH -> downloadToDevice(details, copyAfter = true)
            org.readaloud.app.domain.model.DownloadDestination.ASK -> Unit
        }
    }

    /**
     * M22: a "Both" download chains a copy-after flag through the download
     * worker, whose LAST unit enqueues the copy - so the freshly downloaded
     * files are what uploads. No ServerCopy row is written here: the copy
     * worker owns the job's state.
     */
    private fun downloadToDevice(details: BookDetails, copyAfter: Boolean = false) {
        viewModelScope.launch {
            downloadRepository.downloadBook(bookId, source, details.chapters, copyAfter)
        }
    }

    fun onSheetDismissed() {
        _uiState.update { it.copy(showDestinationSheet = false) }
    }

    /**
     * The librofm download-to-play action (LIBROFM provider design 3/7,
     * plan L3): one whole-book job (manifest -> ZIP -> local files). The
     * per-chapter path refuses this source inside the repository (P3) - the
     * empty chapter list never reaches the generic unit grouping.
     */
    private fun downloadLibroFm() {
        _uiState.update { it.copy(checkingDownload = true, downloadUnavailable = false) }
        viewModelScope.launch {
            val success = catching {
                val fresh = bookRepository.getBookDetails(bookId, source)
                val audio = withContext(Dispatchers.IO) { fresh.detailAudio() }
                _uiState.update { it.copy(details = fresh, audio = audio) }
                observeLibroFiles()
                if (!audio.canDownload || libroFmAuthManager.state.value != LibroFmAuthManager.State.SignedIn) {
                    return@catching false
                }
                downloadRepository.downloadBook(bookId, source, emptyList())
                true
            }.getOrDefault(false)
            _uiState.update { it.copy(checkingDownload = false, downloadUnavailable = !success) }
        }
    }

    fun onCopyToServer() {
        val details = _uiState.value.details ?: return
        // Entitlement gate (decision 6.3, plan Y2.4/R1): only entitled Yandex
        // books copy; the detail button already hides the affordance.
        if (!copyAllowed()) return
        viewModelScope.launch { enqueueCopy(keepLocal = false) }
    }

    private suspend fun enqueueCopy(keepLocal: Boolean) {
        val details = _uiState.value.details ?: return
        // Entitlement gate (decision 6.3, plan Y2.4 layer 3): never enqueue a
        // non-entitled Yandex copy.
        if (!copyAllowed()) return
        val settings = settingsRepository.settings.first()
        // Blocker 1 (the re-check round): the marker-protecting mark. A row
        // that is UPLOAD_SENT or FAILED_PENDING_SCAN keeps its status - the
        // enqueue below starts a worker run that reads the row and goes
        // poll-only, so a repeated "Copy to server" taps cannot upload a
        // duplicate while the first send is still scanning.
        serverCopyRepository.markCopyingUnlessSent(
            org.readaloud.app.domain.model.ServerCopy(bookKey, status = org.readaloud.app.domain.model.CopyStatus.COPYING),
        )
        org.readaloud.app.data.download.AbsCopyWorker.enqueue(
            context = context,
            bookKey = bookKey,
            bookId = bookId,
            source = source.name,
            title = details.book.title,
            author = details.book.author,
            keepLocal = keepLocal,
            wifiOnly = settings.absWifiOnly,
            destination = org.readaloud.app.data.download.AbsCopyDestination(
                serverUrl = settings.absUrl,
                libraryId = settings.absLibraryId,
                folderId = settings.absFolderId,
            ),
        )
    }

    fun onDownloadChapter(chapter: Chapter) {
        if (source == BookSource.LIBRO_FM || !_uiState.value.audio.canDownload || chapter.locked) return
        viewModelScope.launch {
            downloadRepository.downloadChapter(chapter)
        }
    }

    /** F4.3: Retry on a failed download chain - re-enqueues the failed unit
     *  with the chain shape the failure carried (minor 2). */
    fun onRetryDownload() {
        val work = _uiState.value.downloadWork ?: return
        if (!_uiState.value.audio.canDownload || _uiState.value.checkingDownload) return
        if (source == BookSource.LIBRO_FM) {
            downloadLibroFm()
            return
        }
        val unitKey = work.failedUnitKey ?: return
        viewModelScope.launch { downloadRepository.retryUnit(bookId, source, unitKey, work.failedChain) }
    }

    /** F4.3: Cancel on an in-flight or failed download chain. */
    fun onCancelDownload() {
        viewModelScope.launch { downloadRepository.cancelBook(bookId, source) }
    }

    // Downloading replaces the ephemeral manifest with local chapters. Deletion
    // must revoke play just as quickly, even if the details screen stays open.
    private var libroFilesJob: kotlinx.coroutines.Job? = null
    private fun observeLibroFiles() {
        libroFilesJob?.cancel()
        libroFilesJob = viewModelScope.launch {
            chapterDao.observeChapters(bookId, source.name).collect { rows ->
                val current = _uiState.value.details ?: return@collect
                val files = rows.filter { !it.isStale && it.isDownloaded }.map { it.toDomain() }
                val chapters = if (files.isNotEmpty()) files else current.chapters.map { it.copy(localPath = null) }
                val updated = current.copy(chapters = chapters)
                val audio = withContext(Dispatchers.IO) { updated.detailAudio() }
                _uiState.update {
                    if (it.details !== current) it else it.copy(
                        details = updated, audio = audio, downloadedChapterIds = audio.playableIds,
                    )
                }
            }
        }
    }

    private fun restartRatingsForCurrentBook() {
        val book = _uiState.value.details?.book ?: return
        val gen = ++ratingsGen
        ratingsJob?.cancel()
        ratingsJob = viewModelScope.launch {
            val storefront = try {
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
            val local = try {
                storefront?.let {
                    detailRatingsController.loadLocalForBook(book, targetStorefront = it)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                null
            }
            publishRatingsIfCurrent(local, gen, book)

            val liveResult = try {
                storefront?.let {
                    detailRatingsController.refreshLiveForBook(book, targetStorefront = it)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                null
            }
            publishRatingsIfCurrent(liveResult, gen, book)
        }
    }

    private suspend fun publishRatingsIfCurrent(
        result: RatingsPresentation?,
        gen: Long,
        book: org.readaloud.app.domain.model.Book,
    ) {
        fun isCurrentBook(): Boolean {
            val current = _uiState.value.details?.book
            return gen == ratingsGen && current != null && current.id == book.id && current.source == book.source
        }
        if (result == null || !isCurrentBook()) return
        kotlin.coroutines.coroutineContext.ensureActive()
        val settings = settingsRepository.settings.first()
        val chartsEnabled = profileStore.chartsEnabled.first()
        val enabledProviders = DiscoveryScope.enabledSources(settings).map { it.name }.toMutableSet().apply {
            add(ExternalProviderId.APPLE_BOOKS.name)
            if (chartsEnabled) add(ExternalProviderId.AUDIBLE.name)
        }
        if (!isCurrentBook()) return
        kotlin.coroutines.coroutineContext.ensureActive()
        _uiState.update { current ->
            if (current.details?.book?.id == book.id && current.details?.book?.source == book.source) {
                current.copy(sourceRatings = filterPresentationToEnabled(result, enabledProviders))
            } else {
                current
            }
        }
    }

    fun load() {
        viewModelScope.launch {
            _uiState.update { it.copy(status = DetailStatus.Loading, errorKind = null, sourceRatings = null) }
            catching { bookRepository.getBookDetails(bookId, source) }
                .onSuccess { details ->
                    // Design 4.2 (UNCHANGED by contract): the detail page does
                    // not reflect trash state; playing from it restores the
                    // book (the play-start choke point), so resume info keeps
                    // seeing removed books. The resume position itself rides
                    // in the observePosition collector above (F2.6).
                    val hasCachedListeningOptions = catching {
                        !bookDao.getById(bookId, source.name)?.workKey.isNullOrBlank()
                    }.getOrDefault(false)
                    val audio = withContext(Dispatchers.IO) { details.detailAudio() }
                    _uiState.update {
                        it.copy(
                            audio = audio,
                            status = DetailStatus.Success,
                            details = details,
                            hasCachedListeningOptions = hasCachedListeningOptions,
                        )
                    }
                    if (!details.fromCache && !details.book.offlineMetadata) {
                        try {
                            detailRatingsController.persistNativeDetailRating(details.book)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Exception) {
                            // Rating persistence must never displace successfully loaded details.
                        }
                    }
                    restartRatingsForCurrentBook()
                    if (!checkAccessOnly) {
                        lookupEnrichment(details.book)
                        loadAvailableRecordings(details.book, details.book.workKey)
                    }
                    if (source == BookSource.LIBRO_FM) observeLibroFiles()
                }
                .onFailure { e ->
                    // akniga failure ladder: offer the browser fallback when the
                    // token flow or decryption failed (plan Task 5.4)
                    // Browser fallback for the scraping providers whose pages
                    // carry the canonical URL (finding 12: without this branch
                    // a Knigavuhe outage renders a bare network error).
                    val fallback = if (source == BookSource.AKNINGA || source == BookSource.KNIGAVUHE ||
                        source == BookSource.YANDEX_BOOKS || source == BookSource.LITRES ||
                        source == BookSource.YOUTUBE
                    ) {
                        catching { bookRepository.getCachedBook(bookId, source) }.getOrNull()?.url
                            ?: if (source == BookSource.YOUTUBE) {
                                org.readaloud.app.data.remote.youtube.YouTubeLinks.canonicalUrlForBookId(bookId)
                            } else {
                                null
                            }
                    } else {
                        null
                    }
                    _uiState.update {
                        it.copy(
                            status = DetailStatus.Error,
                            errorKind = when {
                                e is org.readaloud.app.data.repository.AknigaBookRepository.AknigaUnavailableException ->
                                    DetailErrorKind.AKNINGA_UNAVAILABLE
                                e is org.readaloud.app.data.repository.KnigavuheBookRepository.KnigavuheUnavailableException ->
                                    DetailErrorKind.KNIGAVUHE_UNAVAILABLE
                                e is org.readaloud.app.data.repository.YandexBookRepository.YandexBooksUnavailableException ->
                                    DetailErrorKind.YANDEX_BOOKS_UNAVAILABLE
                                e is org.readaloud.app.data.repository.YandexBookRepository.YandexSessionExpiredException ->
                                    DetailErrorKind.YANDEX_SESSION_EXPIRED
                                e is org.readaloud.app.data.repository.LibroFmBookRepository.LibroFmUnavailableException ->
                                    DetailErrorKind.LIBROFM_UNAVAILABLE
                                e is org.readaloud.app.data.repository.LitresBookRepository.LitresUnavailableException ->
                                    DetailErrorKind.LITRES_UNAVAILABLE
                                e is org.readaloud.app.data.repository.LitresBookRepository.LitresSessionExpiredException ->
                                    // LI4 wires the auth-manager flip; the row
                                    // offers re-login via the Litres dialog.
                                    DetailErrorKind.LITRES_SESSION_EXPIRED
                                e is org.readaloud.app.data.repository.LibroFmBookRepository.LibroFmSessionExpiredException -> {
                                    // The repository already flipped the auth state
                                    // (L0-verified 401 shape) - the row offers re-login
                                    // via Settings (no WebView for this source).
                                    libroFmAuthManager.markExpired()
                                    DetailErrorKind.LIBROFM_SESSION_EXPIRED
                                }
                                e is org.readaloud.app.data.remote.youtube.YouTubeStreamUnavailableException ->
                                    DetailErrorKind.YOUTUBE_UNAVAILABLE
                                e is java.io.IOException -> DetailErrorKind.NETWORK
                                else -> DetailErrorKind.GENERIC
                            },
                            fallbackUrl = fallback,
                        )
                    }
                }
        }
    }

    /**
     * Phase 16 (Tasks 16.2/16.3): opt-in enrichment lookup on detail open.
     * The setting gates the call (the repository gates it too); an exact match
     * writes the stable workKey back to the cached book so recommendations can
     * dedupe alternate recordings. Original metadata is never overwritten and
     * failures are silent (the line simply stays hidden).
     */
    private fun lookupEnrichment(book: org.readaloud.app.domain.model.Book) {
        viewModelScope.launch {
            val settings = settingsRepository.settings.first()
            if (!settings.enrichmentEnabled) return@launch
            val record = catching { enrichmentRepository.lookup(book) }.getOrNull() ?: return@launch
            val exactWorkKey = record.workKey.takeIf {
                record.confidence == org.readaloud.app.domain.model.EnrichmentConfidence.EXACT
            }
            val savedWork = exactWorkKey != null && catching {
                // Only the verified key changes. The full cached row owns
                // bookmarks and playback-related flags.
                val cached = bookDao.getById(book.id, book.source.name) ?: return@catching false
                if (cached.workKey != exactWorkKey) {
                    bookDao.setWorkKey(book.id, book.source.name, exactWorkKey)
                }
                true
            }.getOrDefault(false)
            _uiState.update {
                it.copy(enrichment = record, hasCachedListeningOptions = it.hasCachedListeningOptions || savedWork)
            }
            if (exactWorkKey != null && exactWorkKey != book.workKey) {
                loadAvailableRecordings(book, exactWorkKey)
            }
        }
    }

    /**
     * Collects the other recordings of a verified work (design 6): the
     * federated search over the enabled sources, filtered to candidates whose
     * EXACT enrichment workKey matches. Mirrors and alternate narrations show
     * here as explicit availability options; tapping one selects that
     * recording explicitly. Playback progress never transfers: each row keeps
     * its own recording identity, and nothing is copied onto another.
     */
    private fun loadAvailableRecordings(
        book: org.readaloud.app.domain.model.Book,
        workKey: String?,
    ) {
        if (workKey.isNullOrBlank()) return
        viewModelScope.launch {
            val results = catching {
                discoveryRepository.findAvailability(
                    org.readaloud.app.domain.model.DiscoveryQuery(
                        text = book.title,
                        sources = if (book.source == BookSource.ABS_SERVER) listOf(book.source) else emptyList(),
                    ),
                )
            }.getOrNull() ?: return@launch
            val others = results.rawRecordings.ifEmpty { results.books }
                .filter { it.source != book.source || it.id != book.id }
                .filter { candidate ->
                    candidate.workKey == workKey ||
                        catching {
                            enrichmentRepository
                                .observeFor("${candidate.source.name}:${candidate.id}")
                                .first()?.workKey
                        }.getOrNull() == workKey
                }
                .distinctBy { "${it.source.name}:${it.id}" }
            _uiState.update { it.copy(availableRecordings = others) }
        }
    }

    fun toggleBookmark() {
        val details = _uiState.value.details ?: return
        val bookmarked = _uiState.value.isBookmarked
        viewModelScope.launch {
            bookRepository.setBookmarked(details.book, !bookmarked)
        }
    }

}