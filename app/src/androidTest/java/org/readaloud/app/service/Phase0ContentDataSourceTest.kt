// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

@file:OptIn(UnstableApi::class)

package org.readaloud.app.service

import android.content.ContentValues
import android.content.Context
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.OkHttpClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Phase0ContentDataSourceTest {
    @Test
    fun contentUriUsesResolverAndMakesZeroHttpCalls() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val resolver = context.contentResolver
        val expected = byteArrayOf(0, 1, 2, 3, 4, 5, 6, 7)
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "phase0-${UUID.randomUUID()}.bin")
            put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: error("MediaStore insert failed")

        try {
            resolver.openOutputStream(uri, "w")!!.use { it.write(expected) }
            resolver.update(
                uri,
                ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) },
                null,
                null,
            )
            val httpCalls = AtomicInteger()
            val httpClient = OkHttpClient.Builder()
                .addInterceptor {
                    httpCalls.incrementAndGet()
                    throw IOException("content URI must not use HTTP")
                }
                .build()

            val dataSource = ReadAloudDataSourceFactory(context, httpClient).createDataSource()
            dataSource.open(DataSpec.Builder().setUri(uri).build())
            val actual = ByteArray(expected.size)
            var offset = 0
            while (offset < actual.size) {
                val count = dataSource.read(actual, offset, actual.size - offset)
                if (count == -1) break
                offset += count
            }
            dataSource.close()

            assertArrayEquals(expected, actual)
            assertEquals(0, httpCalls.get())
        } finally {
            resolver.delete(uri, null, null)
        }
    }
}
