// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

import androidx.test.ext.junit.runners.AndroidJUnit4
import okhttp3.MediaType
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.data.download.closeCopyResponse
import org.readaloud.app.ui.screens.detail.detailAudio
import retrofit2.Response

@RunWith(AndroidJUnit4::class)
class Phase0EntitlementPolicyTest {
    private val yandex = Book("yandex", BookSource.YANDEX_BOOKS, "Book", "Author")
    private val full = Chapter(
        id = "full", bookId = yandex.id, bookSource = yandex.source, position = 1,
        title = "Full", audioUrl = "https://audio.example/full.m4a", durationMs = 10_000L,
    )
    private val preview = full.copy(
        id = "preview", durationMs = 1_000L, fullDurationMs = 10_000L,
    )
    private val locked = full.copy(id = "locked", position = 2, audioUrl = "", locked = true)

    @Test
    fun bothDestinationCannotBypassCopyAllowed() {
        assertFalse(EntitlementPolicy.copyAfter(DownloadDestination.BOTH, copyAllowed = false))
        assertTrue(EntitlementPolicy.copyAfter(DownloadDestination.BOTH, copyAllowed = true))
        assertFalse(EntitlementPolicy.copyAfter(DownloadDestination.DEVICE, copyAllowed = true))
        assertFalse(EntitlementPolicy.copyAfter(DownloadDestination.SERVER, copyAllowed = true))
    }

    @Test
    fun yandexPreviewAndLockedCopiesRemainUnavailable() {
        val previewDetails = BookDetails(yandex, listOf(preview))
        assertEquals(setOf(preview.id), previewDetails.detailAudio().playableIds)
        assertFalse(previewDetails.detailAudio().canDownload)
        assertFalse(EntitlementPolicy.isDownloadEligible(preview))
        assertFalse(EntitlementPolicy.isDownloadEligible(locked))
        assertFalse(
            EntitlementPolicy.copyAllowed(
                details = previewDetails,
                signedIn = true,
                youtubeCopyEnabled = false,
                libroFmPlayable = { false },
            ),
        )
        assertFalse(
            EntitlementPolicy.copyAllowed(
                details = BookDetails(yandex, listOf(full, locked)),
                signedIn = true,
                youtubeCopyEnabled = false,
                libroFmPlayable = { false },
            ),
        )
        assertTrue(
            EntitlementPolicy.copyAllowed(
                details = BookDetails(yandex, listOf(full)),
                signedIn = true,
                youtubeCopyEnabled = false,
                libroFmPlayable = { false },
            ),
        )
        assertFalse(
            EntitlementPolicy.copyAllowed(
                details = BookDetails(yandex, listOf(full)),
                signedIn = false,
                youtubeCopyEnabled = false,
                libroFmPlayable = { false },
            ),
        )
    }

    @Test
    fun markedCopiesStayPollOnlyAndBodiesClose() {
        assertTrue(EntitlementPolicy.isPollOnly(CopyStatus.UPLOAD_SENT))
        assertTrue(EntitlementPolicy.isPollOnly(CopyStatus.FAILED_PENDING_SCAN))
        assertFalse(EntitlementPolicy.isPollOnly(CopyStatus.COPYING))
        assertFalse(EntitlementPolicy.isPollOnly(CopyStatus.FAILED))
        assertFalse(EntitlementPolicy.isPollOnly(null))

        val successBody = TrackingResponseBody()
        closeCopyResponse(Response.success(successBody))
        assertTrue(successBody.closed)

        val errorBody = TrackingResponseBody()
        closeCopyResponse(Response.error<ResponseBody>(500, errorBody))
        assertTrue(errorBody.closed)
    }

    private class TrackingResponseBody : ResponseBody() {
        var closed = false
        override fun contentType(): MediaType? = null
        override fun contentLength(): Long = 0L
        override fun source(): BufferedSource = Buffer()
        override fun close() {
            closed = true
            super.close()
        }
    }
}
