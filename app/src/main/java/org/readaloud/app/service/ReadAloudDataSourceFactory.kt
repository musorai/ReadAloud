package org.readaloud.app.service

import android.content.Context
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import okhttp3.OkHttpClient

/**
 * Per-URI data source dispatch: file:// (downloaded chapters) goes to the
 * default file source, http(s) to OkHttp so the Audiobookshelf auth interceptor
 * can attach the Bearer header (host-scoped, so public sources are untouched).
 */
class ReadAloudDataSourceFactory(
    context: Context,
    private val okHttpClient: OkHttpClient,
) : DataSource.Factory {

    private val defaultFactory = DefaultDataSource.Factory(context)
    private val okHttpFactory = OkHttpDataSource.Factory(okHttpClient)

    override fun createDataSource(): DataSource = DispatchingDataSource(
        defaultFactory.createDataSource(),
        okHttpFactory.createDataSource(),
    )

    private class DispatchingDataSource(
        private val delegate: DataSource,
        private val okHttp: DataSource,
    ) : DataSource {
        private var active: DataSource = delegate
        private var pendingListener: TransferListener? = null

        override fun addTransferListener(transferListener: TransferListener) {
            pendingListener = transferListener
        }

        override fun getUri(): android.net.Uri? = active.getUri()

        override fun open(dataSpec: DataSpec): Long {
            active = if (dataSpec.uri.scheme == "file") delegate else okHttp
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