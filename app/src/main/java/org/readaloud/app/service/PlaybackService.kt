package org.readaloud.app.service

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.core.content.ContextCompat
import androidx.core.os.bundleOf
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import dagger.hilt.android.AndroidEntryPoint
import okhttp3.OkHttpClient
import org.readaloud.app.data.remote.abs.AbsClient
import org.readaloud.app.data.remote.abs.mergeStartPosition
import org.readaloud.app.data.remote.abs.AbsQualified
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.readaloud.app.MainActivity
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.PlaybackPosition
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.domain.repository.PlaybackRepository
import javax.inject.Inject

/**
 * Media3 playback service (Tasks 3.2/3.3/3.4).
 *
 * - Background playback via MediaSessionService; the manifest declares
 *   foregroundServiceType="mediaPlayback" (mandatory on targetSdk 34+).
 * - Auto-advance between chapters is ExoPlayer's default queue behavior.
 * - Error recovery: one retry on the current item, then advance to the next
 *   chapter; after 3 consecutive failed chapters playback stops (the player UI
 *   surfaces the error through its own Player.Listener on the controller).
 * - Playback position is saved every 5 seconds while playing and on destroy,
 *   scoped per (bookId, source).
 */
@AndroidEntryPoint
class PlaybackService : MediaSessionService() {

    @Inject lateinit var bookRepository: BookRepository

    @Inject lateinit var playbackRepository: PlaybackRepository

    @Inject lateinit var playbackSessionHolder: PlaybackSessionHolder

    @Inject @AbsQualified
    lateinit var absOkHttpClient: OkHttpClient

    @Inject lateinit var absClient: AbsClient

    private var mediaSession: MediaSession? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var positionSaveJob: Job? = null
    private var consecutiveErrors = 0
    private var retriedCurrentItem = false

    override fun onCreate() {
        super.onCreate()

        val player = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.CONTENT_TYPE_SPEECH)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            // OkHttp-backed data source so Audiobookshelf streams carry the
            // Bearer header; file:// (downloaded chapters) stays on the default
            // file source. The interceptor is host-scoped.
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(this)
                    .setDataSourceFactory(ReadAloudDataSourceFactory(this, absOkHttpClient)),
            )
            .build()

        val session = MediaSession.Builder(this, player)
            .setSessionActivity(sessionActivityIntent())
            .build()

        player.addListener(playerListener)
        mediaSession = session
        startPositionSaving(player)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY_BOOK -> {
                val bookId = intent.getStringExtra(EXTRA_BOOK_ID)
                val sourceName = intent.getStringExtra(EXTRA_SOURCE)
                val source = sourceName?.let { runCatching { BookSource.valueOf(it) }.getOrNull() }
                if (bookId != null && source != null) {
                    loadAndPlay(
                        bookId = bookId,
                        source = source,
                        chapterId = intent.getStringExtra(EXTRA_CHAPTER_ID),
                        startPositionMs = intent.getLongExtra(EXTRA_POSITION_MS, -1L),
                    )
                }
            }

            ACTION_STOP -> {
                mediaSession?.player?.stop()
                playbackSessionHolder.clear()
                stopSelf()
            }
        }
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onDestroy() {
        mediaSession?.player?.let { saveCurrentPosition(it, force = true) }
        playbackSessionHolder.clear()
        positionSaveJob?.cancel()
        serviceScope.cancel()
        mediaSession?.run {
            player.release()
            release()
        }
        mediaSession = null
        super.onDestroy()
    }

    private fun loadAndPlay(bookId: String, source: BookSource, chapterId: String?, startPositionMs: Long) {
        serviceScope.launch {
            val player = mediaSession?.player ?: return@launch
            try {
                val details = bookRepository.getBookDetails(bookId, source)
                if (details.chapters.isEmpty()) {
                    stopSelf()
                    return@launch
                }

                // Entitlement boundary (Yandex plan Y2.4/R2): the queue is the
                // current session's PLAYABLE set - playback stops cleanly at
                // the end of the last playable chapter; locked rows render the
                // paywall affordances in the detail UI, never the queue.
                val playableChapters = if (details.chapters.any { it.locked }) {
                    details.chapters.takeWhile { !it.locked }
                } else {
                    details.chapters
                }
                if (playableChapters.isEmpty()) {
                    stopSelf()
                    return@launch
                }

                // Server-side resume: seed from the server when the caller did not
                // pass an explicit position (merge rule: server value when newer,
                // ties and missing timestamps prefer the server).
                var startPosition = startPositionMs
                if (source == BookSource.ABS_SERVER && startPositionMs < 0) {
                    val server = runCatching {
                        absClient.progressAll().firstOrNull {
                            it.libraryItemId == bookId && it.episodeId == null
                        }
                    }.getOrNull()
                    startPosition = mergeStartPosition(startPositionMs, server) ?: startPositionMs
                }

                val items = playableChapters.map { chapter ->
                    MediaItem.Builder()
                        .setUri(chapter.audioUrl)
                        .setMediaId(chapter.id)
                        .apply {
                            // akniga delivers ONE MP3 per book with chapters as time
                            // offsets, so every chapter must be clipped to its range:
                            // without an end boundary, playback runs past the chapter
                            // into the next one and auto-advance never fires.
                            // LibriVox chapters are separate files - natural
                            // end-of-item works there, no clipping needed.
                            // Yandex PARTIAL chapters (fullDurationMs set, plan
                            // R3): the served media overshoots the stated preview
                            // by up to one 10s HLS segment - clip to the stated
                            // duration so the window edge is exact (Y0.8 verdict:
                            // the server truncates to ~preview+segment; the clip
                            // makes the rendered boundary match the UI's number).
                            if (chapter.bookSource == BookSource.AKNINGA) {
                                val clipBuilder = MediaItem.ClippingConfiguration.Builder()
                                    .setStartPositionMs(chapter.startOffsetMs)
                                if (chapter.durationMs != null && chapter.durationMs > 0) {
                                    clipBuilder.setEndPositionMs(chapter.startOffsetMs + chapter.durationMs)
                                }
                                setClippingConfiguration(clipBuilder.build())
                            } else if (chapter.bookSource == BookSource.YANDEX_BOOKS &&
                                chapter.fullDurationMs != null && chapter.durationMs != null &&
                                chapter.durationMs > 0
                            ) {
                                setClippingConfiguration(
                                    MediaItem.ClippingConfiguration.Builder()
                                        .setEndPositionMs(chapter.durationMs)
                                        .build(),
                                )
                            }
                        }
                        .setMediaMetadata(
                            MediaMetadata.Builder()
                                .setTitle(chapter.title)
                                .setArtist(details.book.author)
                                .setAlbumTitle(details.book.title)
                                .setArtworkUri(details.book.coverUrl?.toUriOrNull())
                                // Book/chapter identity travels in metadata extras because
                                // MediaItem has no generic tag slot in Media3 1.11
                                .setExtras(
                                    bundleOf(
                                        EXTRA_TAG_BOOK_ID to details.book.id,
                                        EXTRA_TAG_SOURCE to source.name,
                                        EXTRA_TAG_CHAPTER_ID to chapter.id,
                                    ) as Bundle,
                                )
                                .build(),
                        )
                        .build()
                }

                player.setMediaItems(items)
                val startIndex = if (chapterId != null) {
                    val requested = playableChapters.indexOfFirst { it.id == chapterId }
                    // Resume-at-locked (plan Y2.4/R2): a progress row pointing at
                    // a now-locked chapter clamps to the LAST playable chapter -
                    // playback then ends at the boundary with the paywall row.
                    if (requested >= 0) requested else {
                        playableChapters.lastIndex.coerceAtLeast(0)
                    }
                } else {
                    0
                }
                player.seekTo(startIndex, if (startPosition >= 0) startPosition else 0L)
                player.prepare()
                player.playWhenReady = true

                // Continue-listing removal design 4.4/4.5, wired at the single
                // play-start choke point so playback from ANY surface (search,
                // library, trash detail) restores. Both hooks fire only AFTER
                // the queue is successfully set up: a book with empty chapters
                // or a failed queue build restores nothing and holds no session
                // (the early exits above return before this point).
                playbackSessionHolder.set(bookId, source)
                playbackRepository.restoreFromContinue(bookId, source)
            } catch (e: Exception) {
                // Queue could not be loaded; nothing sensible to play
                stopSelf()
            }
        }
    }

    private val playerListener = object : Player.Listener {

        override fun onPlayerError(error: PlaybackException) {
            val player = mediaSession?.player ?: return
            if (!retriedCurrentItem) {
                // First failure: retry the current item once (Task 3.4)
                retriedCurrentItem = true
                player.prepare()
                player.playWhenReady = true
                return
            }
            retriedCurrentItem = false
            consecutiveErrors++
            if (consecutiveErrors >= MAX_CONSECUTIVE_ERRORS || !player.hasNextMediaItem()) {
                // Unrecoverable: stop and let the UI surface the error
                player.playWhenReady = false
                return
            }
            // Advance past the broken chapter
            player.seekToNext()
            player.prepare()
            player.playWhenReady = true
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            retriedCurrentItem = false
            consecutiveErrors = 0
            saveCurrentPosition(mediaSession?.player, force = true)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED) {
                mediaSession?.player?.let { saveCurrentPosition(it, force = true) }
            }
        }
    }

    private fun startPositionSaving(player: ExoPlayer) {
        positionSaveJob = serviceScope.launch {
            while (isActive) {
                delay(POSITION_SAVE_INTERVAL_MS)
                saveCurrentPosition(player)
            }
        }
    }

    private fun saveCurrentPosition(player: Player?, force: Boolean = false) {
        val item = player?.currentMediaItem ?: return
        val extras = item.mediaMetadata.extras ?: return
        val bookId = extras.getString(EXTRA_TAG_BOOK_ID) ?: return
        val chapterId = extras.getString(EXTRA_TAG_CHAPTER_ID) ?: return
        val sourceName = extras.getString(EXTRA_TAG_SOURCE) ?: return
        if (!force && !player.isPlaying) return
        val positionMs = player.currentPosition.coerceAtLeast(0)
        if (sourceName == BookSource.ABS_SERVER.name) {
            val durationMs = player.duration.coerceAtLeast(0)
            serviceScope.launch {
                runCatching { absClient.reportProgress(bookId, positionMs, durationMs) }
            }
        }
        serviceScope.launch {
            playbackRepository.savePosition(
                PlaybackPosition(
                    bookId = bookId,
                    bookSource = runCatching { BookSource.valueOf(sourceName) }.getOrDefault(BookSource.LIBRIVOX),
                    chapterId = chapterId,
                    positionMs = positionMs,
                    updatedAt = System.currentTimeMillis(),
                )
            )
        }
    }

    private fun sessionActivityIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        return PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private fun String.toUriOrNull(): android.net.Uri? = runCatching { android.net.Uri.parse(this) }.getOrNull()

    companion object {
        const val ACTION_PLAY_BOOK = "org.readaloud.app.action.PLAY_BOOK"
        const val ACTION_STOP = "org.readaloud.app.action.STOP"
        const val EXTRA_BOOK_ID = "book_id"
        const val EXTRA_SOURCE = "source"
        const val EXTRA_CHAPTER_ID = "chapter_id"
        const val EXTRA_POSITION_MS = "position_ms"

        // Keys inside MediaMetadata extras identifying the playing book/chapter
        const val EXTRA_TAG_BOOK_ID = "tag_book_id"
        const val EXTRA_TAG_SOURCE = "tag_source"
        const val EXTRA_TAG_CHAPTER_ID = "tag_chapter_id"

        private const val POSITION_SAVE_INTERVAL_MS = 5_000L
        private const val MAX_CONSECUTIVE_ERRORS = 3

        /** Starts playback of a book. [chapterId]/[startPositionMs] resume from a saved position. */
        fun startPlayback(
            context: Context,
            bookId: String,
            source: BookSource,
            chapterId: String? = null,
            startPositionMs: Long = -1L,
        ) {
            val intent = Intent(context, PlaybackService::class.java).apply {
                action = ACTION_PLAY_BOOK
                putExtra(EXTRA_BOOK_ID, bookId)
                putExtra(EXTRA_SOURCE, source.name)
                chapterId?.let { putExtra(EXTRA_CHAPTER_ID, it) }
                if (startPositionMs >= 0) putExtra(EXTRA_POSITION_MS, startPositionMs)
            }
            ContextCompat.startForegroundService(context, intent)
        }
    }
}