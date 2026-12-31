// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.youtube

import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Bounded-Range downloader for YouTube progressive M4A audio.
 *
 * Why this exists (verified live 2026-12-22):
 * - Open-ended googlevideo GETs (no `Range` header or `Range: bytes=0-`) are NOT
 *   served reliably for progressive downloads: plain GET trickles/stalls and
 *   `bytes=0-` returns HTTP 206 headers with immediate zero-byte EOF.
 * - Explicit BOUNDED ranges (`bytes=start-end`) return HTTP 206 and download at
 *   3–5 MB/s (an 11.7 MB track downloaded in 3.07s via 4 MB chunks).
 *
 * Splice-safety invariants:
 * - Chunks are read fully into RAM and only then written to `.part` at `pos`,
 *   truncating any interrupted trailing partial write (`setLength(pos)` first).
 * - Every 206 `Content-Range` start must equal `pos` and its total must equal the
 *   download's total size; link `expectedSizeBytes` must also match.
 * - On 401/403/410 the URL is invalidated and re-resolved via the resolver with a
 *   STRICT pinned itag (`itag=0` with `requireSameStickyItag=true` so an existing
 *   sticky choice never changes encoding mid-file) and total size verified.
 */
class YouTubeChunkedDownloader(
    private val resolver: YouTubeStreamResolver,
    baseClient: OkHttpClient,
    private val chunkSizeBytes: Long = DEFAULT_CHUNK_BYTES,
) {

    enum class Status { COMPLETE, STOPPED, FAILED }

    data class Outcome(
        val status: Status,
        val bytesWritten: Long = 0L,
        val totalBytes: Long = 0L,
        val message: String? = null,
    )

    private val httpClient: OkHttpClient = baseClient.newBuilder()
        .cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(true)
        .followSslRedirects(true)
        .callTimeout(0, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    suspend fun downloadToPart(
        linkUrl: String,
        partFile: File,
        isStopped: () -> Boolean = { false },
        onProgress: suspend (written: Long, total: Long) -> Unit = { _, _ -> },
    ): Outcome = withContext(Dispatchers.IO) {
        try {
            val link = linkUrl.toHttpUrlOrNull()?.let(YouTubeLinks::parseLinkUrl)
                ?: return@withContext Outcome(Status.FAILED, message = "Not a YouTube link URL")

            var resolved = try {
                resolver.resolve(link.videoId, link.itag)
            } catch (e: Exception) {
                return@withContext Outcome(Status.FAILED, message = e.message ?: "resolve failed")
            }

            var totalHint: Long? = (link.expectedSizeBytes ?: resolved.contentLength.takeIf { it > 0 })
            var pos = partFile.takeIf { it.exists() }?.length() ?: 0L
            if (totalHint != null && pos > totalHint) {
                // Oversized leftover `.part` from another encoding — never append; start clean.
                partFile.delete()
                pos = 0L
            }

            partFile.parentFile?.mkdirs()
            var urlRefreshes = 0
            var done = false
            val raf = RandomAccessFile(partFile, "rw")
            try {
                while (!done) {
                    if (isStopped()) {
                        raf.close()
                        return@withContext Outcome(Status.STOPPED, pos, totalHint ?: pos)
                    }
                    val hint = totalHint
                    if (hint != null && pos >= hint) {
                        done = true
                        break
                    }
                    val reqEnd = minOf(pos + chunkSizeBytes - 1, (hint ?: (pos + chunkSizeBytes)) - 1)
                    val expectedMax = reqEnd - pos + 1

                    var ioAttempts = 0
                    var advanced = false
                    while (!advanced) {
                        if (isStopped()) {
                            raf.close()
                            return@withContext Outcome(Status.STOPPED, pos, totalHint ?: pos)
                        }
                        val req = Request.Builder()
                            .url(resolved.url)
                            .header("Range", "bytes=$pos-$reqEnd")
                            .build()

                        try {
                            httpClient.newCall(req).execute().use { resp ->
                                if (resp.code == 401 || resp.code == 403 || resp.code == 410) {
                                    if (urlRefreshes >= MAX_URL_REFRESHES) {
                                        throw YouTubeStreamUnavailableException("Too many googlevideo URL refreshes at byte $pos")
                                    }
                                    urlRefreshes++
                                    resolver.invalidate(link.videoId, resolved.url)
                                    resolved = resolver.resolve(
                                        link.videoId,
                                        link.itag,
                                        forceRefresh = true,
                                        requireSameStickyItag = link.itag == 0,
                                    )
                                    // Retry loop continues with fresh URL (no sleep needed).
                                    return@use
                                }

                                if (resp.code in 500..599) {
                                    throw IOException("HTTP ${resp.code} on range $pos-$reqEnd")
                                }
                                if (resp.code != 206) {
                                    throw YouTubeStreamUnavailableException("Unexpected HTTP ${resp.code} on bounded range $pos-$reqEnd")
                                }

                                val cr = parseContentRange(resp.header("Content-Range"))
                                    ?: throw IOException("Missing Content-Range on 206 at $pos")
                                if (cr.start != pos) {
                                    throw YouTubeStreamUnavailableException("Content-Range start ${cr.start} != $pos")
                                }
                                if (cr.total != null) {
                                    val t = cr.total
                                    val expectedT = link.expectedSizeBytes ?: totalHint
                                    if (expectedT != null && expectedT != t) {
                                        throw YouTubeStreamUnavailableException(
                                            "Byte size changed mid-download ($expectedT -> $t) at $pos",
                                        )
                                    }
                                    totalHint = t
                                }
                                val boundedEnd = minOf(pos + expectedMax - 1, cr.end)
                                val toRead = (boundedEnd - pos + 1).toInt()
                                if (toRead <= 0) throw IOException("Non-positive range length at $pos")

                                val buf = ByteArray(toRead)
                                var readTotal = 0
                                val input = resp.body!!.byteStream()
                                while (readTotal < toRead) {
                                    val n = input.read(buf, readTotal, toRead - readTotal)
                                    if (n == -1) throw EOFException("Range body ended at $readTotal/$toRead bytes")
                                    readTotal += n
                                }
                                // Chunk complete in memory -> atomic append at exact offset.
                                raf.setLength(pos)
                                raf.seek(pos)
                                raf.write(buf)
                                pos += toRead
                                onProgress(pos, totalHint ?: maxOf(pos, resolved.contentLength))
                                if (cr.total != null && pos >= cr.total) {
                                    totalHint = cr.total
                                    done = true
                                }
                                advanced = true
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: YouTubeStreamUnavailableException) {
                            raf.close()
                            return@withContext Outcome(Status.FAILED, pos, totalHint ?: pos, e.message)
                        } catch (e: IOException) {
                            ioAttempts++
                            if (ioAttempts >= MAX_CHUNK_IO_RETRIES) {
                                raf.close()
                                return@withContext Outcome(Status.FAILED, pos, totalHint ?: pos, e.message)
                            }
                            delay(300L * ioAttempts)
                        }
                    }
                }
                raf.close()
                val finalSize = partFile.length()
                val expectedFinal = totalHint ?: finalSize
                if (finalSize != expectedFinal) {
                    Outcome(Status.FAILED, finalSize, expectedFinal, "Final size $finalSize != $expectedFinal")
                } else {
                    onProgress(finalSize, expectedFinal)
                    Outcome(Status.COMPLETE, finalSize, expectedFinal)
                }
            } finally {
                runCatching { raf.close() }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Outcome(Status.FAILED, message = e.message ?: "chunk download failed")
        }
    }

    suspend fun downloadToFinal(
        linkUrl: String,
        targetFile: File,
        isStopped: () -> Boolean = { false },
        onProgress: suspend (written: Long, total: Long) -> Unit = { _, _ -> },
    ): Outcome {
        val part = File(targetFile.parentFile, targetFile.name + ".part")
        val outcome = downloadToPart(linkUrl, part, isStopped, onProgress)
        if (outcome.status != Status.COMPLETE) return outcome
        if (targetFile.exists() && !targetFile.delete()) {
            return Outcome(Status.FAILED, message = "Could not replace target file")
        }
        return if (part.renameTo(targetFile)) {
            outcome.copy()
        } else {
            Outcome(Status.FAILED, message = "Could not rename .part to target")
        }
    }

    private data class ContentRange(val start: Long, val end: Long, val total: Long?)

    private fun parseContentRange(header: String?): ContentRange? {
        val match = header?.let { CONTENT_RANGE_REGEX.find(it) } ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val end = match.groupValues[2].toLongOrNull() ?: return null
        val total = match.groupValues[3].takeIf { it != "*" }?.toLongOrNull()
        return ContentRange(start, end, total)
    }

    companion object {
        private const val DEFAULT_CHUNK_BYTES = 4L * 1024 * 1024 // 4 MB bounded ranges verified at ~3.8 MB/s
        private const val MAX_CHUNK_IO_RETRIES = 4
        private const val MAX_URL_REFRESHES = 8
        private val CONTENT_RANGE_REGEX = Regex("bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)", RegexOption.IGNORE_CASE)
    }
}
