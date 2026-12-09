package org.readaloud.app.ui.screens.detail

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.readaloud.app.data.local.db.dao.ChapterDao
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.Chapter
import org.readaloud.app.domain.model.PlaybackPosition
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.domain.repository.DownloadRepository
import org.readaloud.app.domain.repository.PlaybackRepository
import javax.inject.Inject

enum class DetailStatus { Loading, Success, Error }

/** Error kinds mapped to localized strings in the UI. */
enum class DetailErrorKind { NETWORK, GENERIC, AKNINGA_UNAVAILABLE, KNIGAVUHE_UNAVAILABLE, YANDEX_BOOKS_UNAVAILABLE, YANDEX_SESSION_EXPIRED }

data class BookDetailUiState(
    val status: DetailStatus = DetailStatus.Loading,
    val details: BookDetails? = null,
    val isBookmarked: Boolean = false,
    val resumePosition: PlaybackPosition? = null,
    val downloadedChapterIds: Set<String> = emptySet(),
    val errorKind: DetailErrorKind? = null,
    /** akniga fallback: open the book page in a browser when the token flow fails. */
    val fallbackUrl: String? = null,
    /** A server URL is configured; copy-to-server becomes available. */
    val serverConfigured: Boolean = false,
    val showDestinationSheet: Boolean = false,
    /** Copy state of this book on the server, null when never copied. */
    val copyStatus: org.readaloud.app.domain.model.CopyStatus? = null,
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
)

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
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    val bookId: String = savedStateHandle["bookId"] ?: error("bookId argument missing")
    val source: BookSource = runCatching { BookSource.valueOf(savedStateHandle["source"] ?: "") }
        .getOrDefault(BookSource.LIBRIVOX)

    private val _uiState = MutableStateFlow(BookDetailUiState())
    val uiState: StateFlow<BookDetailUiState> = _uiState.asStateFlow()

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
        viewModelScope.launch {
            bookRepository.getBookmarks().collect { bookmarks ->
                _uiState.update {
                    it.copy(isBookmarked = bookmarks.any { b -> b.id == bookId && b.source == source })
                }
            }
        }
        // Download state per chapter, live from Room
        viewModelScope.launch {
            chapterDao.observeChapters(bookId, source.name).collect { entities ->
                _uiState.update {
                    it.copy(downloadedChapterIds = entities.filter { e -> e.isDownloaded }.map { e -> e.id }.toSet())
                }
            }
        }
        viewModelScope.launch {
            settingsRepository.settings.collect { settings ->
                _uiState.update { it.copy(serverConfigured = settings.absUrl.isNotBlank()) }
            }
        }
        viewModelScope.launch {
            serverCopyRepository.observeCopies().collect { copies ->
                _uiState.update { it.copy(copyStatus = copies.firstOrNull { c -> c.bookKey == bookKey }?.status) }
            }
        }
        // Phase 12: which follow kinds (author/narrator of this book) are active.
        viewModelScope.launch {
            followRepository.observeFollows().collect { follows ->
                _uiState.update {
                    it.copy(
                        followedKinds = follows
                            .filter { f -> f.source == source && f.type in FOLLOWABLE_KINDS }
                            .map { it.type.name }
                            .toSet(),
                    )
                }
            }
        }
    }

    private companion object {
        val FOLLOWABLE_KINDS = setOf(
            org.readaloud.app.domain.model.FollowEntityType.AUTHOR,
            org.readaloud.app.domain.model.FollowEntityType.NARRATOR,
        )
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

    /** Locked chapter rows: the entitlement boundary the paywall UI renders. */
    val yandexLockedCount: Int
        get() = if (source == BookSource.YANDEX_BOOKS) {
            _uiState.value.details?.chapters?.count { it.locked } ?: 0
        } else 0

    /** Copy-to-server is offered only for entitled Yandex books (decision 6.3). */
    fun yandexCopyAllowed(): Boolean = source != BookSource.YANDEX_BOOKS || yandexEntitled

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
        val details = _uiState.value.details ?: return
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
                    if (yandexCopyAllowed()) enqueueCopy(keepLocal = false) else downloadToDevice(details)
                DestinationAction.BOTH -> {
                    downloadToDevice(details)
                    if (yandexCopyAllowed()) enqueueCopy(keepLocal = true)
                }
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
            org.readaloud.app.domain.model.DownloadDestination.BOTH -> {
                downloadToDevice(details)
                enqueueCopy(keepLocal = true)
            }
            org.readaloud.app.domain.model.DownloadDestination.ASK -> Unit
        }
    }

    private fun downloadToDevice(details: BookDetails) {
        viewModelScope.launch {
            downloadRepository.downloadBook(bookId, source, details.chapters)
        }
    }

    fun onSheetDismissed() {
        _uiState.update { it.copy(showDestinationSheet = false) }
    }

    fun onCopyToServer() {
        val details = _uiState.value.details ?: return
        // Entitlement gate (decision 6.3, plan Y2.4/R1): only entitled Yandex
        // books copy; the detail button already hides the affordance.
        if (!yandexCopyAllowed()) return
        viewModelScope.launch { enqueueCopy(keepLocal = false) }
    }

    private suspend fun enqueueCopy(keepLocal: Boolean) {
        val details = _uiState.value.details ?: return
        if (!yandexCopyAllowed()) return
        serverCopyRepository.upsert(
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
        )
    }

    fun onDownloadChapter(chapter: Chapter) {
        viewModelScope.launch {
            downloadRepository.downloadChapter(chapter)
        }
    }

    fun load() {
        viewModelScope.launch {
            _uiState.update { it.copy(status = DetailStatus.Loading, errorKind = null) }
            runCatching { bookRepository.getBookDetails(bookId, source) }
                .onSuccess { details ->
                    // Design 4.2 (UNCHANGED by contract): the detail page does
                    // not reflect trash state; playing from it restores the
                    // book (the play-start choke point), so resume info keeps
                    // seeing removed books.
                    val position = playbackRepository.getPosition(bookId, source)
                    _uiState.update {
                        it.copy(
                            status = DetailStatus.Success,
                            details = details,
                            resumePosition = position,
                        )
                    }
                    lookupEnrichment(details.book)
                    loadAvailableRecordings(details.book, details.book.workKey)
                }
                .onFailure { e ->
                    // akniga failure ladder: offer the browser fallback when the
                    // token flow or decryption failed (plan Task 5.4)
                    // Browser fallback for the scraping providers whose pages
                    // carry the canonical URL (finding 12: without this branch
                    // a Knigavuhe outage renders a bare network error).
                    val fallback = if (source == BookSource.AKNINGA || source == BookSource.KNIGAVUHE ||
                        source == BookSource.YANDEX_BOOKS
                    ) {
                        runCatching { bookRepository.getCachedBook(bookId, source) }.getOrNull()?.url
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
            val record = runCatching { enrichmentRepository.lookup(book) }.getOrNull() ?: return@launch
            record.workKey?.let { workKey ->
                runCatching {
                    val cached = bookDao.getById(book.id, book.source.name)
                    if (cached != null && cached.workKey != workKey) {
                        bookDao.upsert(cached.copy(workKey = workKey))
                    }
                }
            }
            _uiState.update { it.copy(enrichment = record) }
            if (record.confidence == org.readaloud.app.domain.model.EnrichmentConfidence.EXACT) {
                loadAvailableRecordings(book, record.workKey)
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
            val results = runCatching {
                discoveryRepository.search(
                    org.readaloud.app.domain.model.DiscoveryQuery(text = book.title),
                )
            }.getOrNull() ?: return@launch
            val others = results.books
                .filter { it.source != book.source || it.id != book.id }
                .filter { candidate ->
                    candidate.workKey == workKey ||
                        runCatching {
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