package org.readaloud.app.service

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import org.readaloud.app.data.remote.abs.AbsClient
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Progress reporting seam (review remediation plan F2.5, A17): the service
 * pushes the position to the source that tracks server-side progress
 * (Audiobookshelf) through THIS interface, never through the client directly.
 * F3.7 implements the ABS coordinate mapping (book/item/episode ids) behind
 * it without touching the service again.
 */
interface ProgressReporter {

    /**
     * Reports the position of [bookId] at [positionMs]; [durationMs] is the
     * player's duration for the current item when known (0 when not).
     */
    suspend fun report(bookId: String, positionMs: Long, durationMs: Long)
}

@Singleton
class AbsProgressReporter @Inject constructor(
    private val absClient: AbsClient,
) : ProgressReporter {

    override suspend fun report(bookId: String, positionMs: Long, durationMs: Long) {
        absClient.reportProgress(bookId, positionMs, durationMs)
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class ProgressReporterModule {

    @Binds
    @Singleton
    abstract fun bindProgressReporter(impl: AbsProgressReporter): ProgressReporter
}
