// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

@file:OptIn(UnstableApi::class)

package org.readaloud.app.service

import android.content.Context
// The import is what the @file:OptIn above resolves to: AndroidX's OptIn, the
// one Media3's UnstableApi is annotated for. Without it Kotlin would resolve
// its own kotlin.OptIn and warn that it has no effect here.
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import okhttp3.OkHttpClient

/**
 * Per-URI data source dispatch: file:// (downloaded chapters) and content://
 * (SAF books) go to the default resolver-backed source; http(s) goes to OkHttp
 * so the Audiobookshelf auth interceptor can attach the Bearer header
 * (host-scoped, so public sources are untouched).
 *
 * The file opts into Media3's `@UnstableApi` surface: `DataSource`,
 * `DataSource.Factory`, `DataSpec` and `TransferListener` are all marked
 * unstable, and there is no stable alternative for a custom data source.
 */
class ReadAloudDataSourceFactory(
    context: Context,
    private val okHttpClient: OkHttpClient,
    /** LI3.2/LI5.1 (LITRES_PROVIDER_DESIGN 7): the Litres media client -
     *  cookie jar + `session-id` header + the chapter-link resolver. The
     *  Litres chapter `audioUrl` is the LINK ENDPOINT; this client fetches
     *  the JSON and rewrites the request to the signed content URL
     *  (~19-min TTL) transparently, with the Range header preserved. */
    private val litresMediaClient: OkHttpClient? = null,
    /** YouTube media client: resolves `/readaloud-link/` link URLs to fresh progressive M4A. */
    private val youtubeMediaClient: OkHttpClient? = null,
) : DataSource.Factory {

    private val defaultFactory = DefaultDataSource.Factory(context)
    private val okHttpFactory = OkHttpDataSource.Factory(okHttpClient)
    private val litresFactory = litresMediaClient?.let { OkHttpDataSource.Factory(it) }
    private val youtubeFactory = youtubeMediaClient?.let { OkHttpDataSource.Factory(it) }

    override fun createDataSource(): DataSource = DispatchingDataSource(
        defaultFactory.createDataSource(),
        okHttpFactory.createDataSource(),
        litresFactory?.createDataSource(),
        youtubeFactory?.createDataSource(),
    )

    private class DispatchingDataSource(
        private val delegate: DataSource,
        private val okHttp: DataSource,
        private val litres: DataSource?,
        private val youtube: DataSource?,
    ) : DataSource {
        private var active: DataSource = delegate
        private var pendingListener: TransferListener? = null

        override fun addTransferListener(transferListener: TransferListener) {
            pendingListener = transferListener
        }

        override fun getUri(): android.net.Uri? = active.getUri()

        override fun open(dataSpec: DataSpec): Long {
            val isLocal = dataSpec.uri.scheme == "file" || dataSpec.uri.scheme == "content"
            // The Litres chapter `audioUrl` is the chapter-link endpoint:
            // the litres media client resolves it to the signed content URL
            // per open (LI0.4: ~19-min TTL; a stale link answers 401 -> the
            // player's rebuild refetches the details, design 7).
            val isLitresChapter = litres != null &&
                dataSpec.uri.host?.endsWith("litres.ru") == true &&
                dataSpec.uri.encodedPath?.endsWith("/link") == true
            val isYoutubeLink = youtube != null &&
                (dataSpec.uri.scheme == "https" || dataSpec.uri.scheme == "http") &&
                dataSpec.uri.host == "www.youtube.com" &&
                dataSpec.uri.encodedPath?.startsWith(
                    org.readaloud.app.data.remote.youtube.YouTubeLinks.LINK_PATH_PREFIX,
                ) == true
            active = when {
                isLocal -> delegate
                isLitresChapter -> litres
                isYoutubeLink -> youtube
                else -> okHttp
            }
            pendingListener?.let { active.addTransferListener(it) }
            pendingListener = null
            return active.open(dataSpec)
        }

        override fun read(buf: ByteArray, offset: Int, readLength: Int): Int =
            active.read(buf, offset, readLength)

        override fun close() {
            active.close()
        }
    }
}