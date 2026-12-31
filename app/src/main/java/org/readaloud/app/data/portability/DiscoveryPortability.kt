// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.portability

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl

data class PortabilityReview internal constructor(
    internal val previous: Map<String, JsonElement>,
    internal val merge: PortableMerge,
    internal val remote: WebDavReview? = null,
) {
    val records: Int get() = merge.merged.values().size + merge.conflicts.size
    val conflicts: List<PortableConflict> get() = merge.conflicts
}

internal data class WebDavReview(val url: HttpUrl, val etag: String?, val username: String)

@Singleton
class DiscoveryPortability @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: PortableDiscoveryRepository,
    private val webDav: PrivateWebDav,
) {
    private val operations = Mutex()

    suspend fun export(uri: Uri, password: CharArray) = withContext(Dispatchers.IO) {
        val payload = PortableSnapshot().update(repository.values())
        val encrypted = DiscoveryBackup.encrypt(payload, password)
        checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { stream ->
            stream.write(encrypted)
        }
    }

    suspend fun reviewFile(uri: Uri, password: CharArray): PortabilityReview = withContext(Dispatchers.IO) {
        val bytes = checkNotNull(context.contentResolver.openInputStream(uri)).use(DiscoveryBackup::read)
        val incoming = DiscoveryBackup.decrypt(bytes, password)
        val local = repository.values()
        PortabilityReview(local, repository.previewImport(local, incoming))
    }

    suspend fun reviewServer(endpoint: String, username: String, serverPassword: String, password: CharArray): PortabilityReview =
        withContext(Dispatchers.IO) {
            val url = webDav.target(endpoint)
            val remote = webDav.read(url, username, serverPassword)
            val baseFile = baseline(url, username)
            val base = if (baseFile.baseFile.exists()) {
                baseFile.openRead().use { DiscoveryBackup.decrypt(DiscoveryBackup.read(it), password) }
            } else PortableSnapshot()
            if (remote.encrypted == null && base.records.isNotEmpty()) throw WebDavConflictException()
            val local = repository.values()
            val remoteSnapshot = remote.encrypted?.let { DiscoveryBackup.decrypt(it, password) } ?: PortableSnapshot()
            repository.validate(remoteSnapshot)
            val current = base.update(local)
            PortabilityReview(local, mergePortable(base, current, remoteSnapshot), WebDavReview(url, remote.etag, username))
        }

    suspend fun apply(review: PortabilityReview, choices: Map<String, Boolean>, serverPassword: String, password: CharArray) {
        operations.withLock {
            withContext(Dispatchers.IO) {
                val merged = review.merge.resolved(choices)
                val remote = review.remote
                repository.validate(merged)
                if (repository.values() != review.previous) throw StaleRestoreException()
                if (remote == null) {
                    repository.apply(review.previous, merged)
                } else {
                    val encrypted = DiscoveryBackup.encrypt(merged, password)
                    webDav.write(remote.url, remote.username, serverPassword, encrypted, remote.etag)
                    repository.apply(review.previous, merged)
                    writeBaseline(baseline(remote.url, remote.username), encrypted)
                }
            }
        }
    }

    private fun baseline(url: HttpUrl, username: String): AtomicFile {
        val key = MessageDigest.getInstance("SHA-256")
            .digest("${url.toString().length}:$url$username".toByteArray()).joinToString("") { "%02x".format(it) }
        return AtomicFile(File(context.noBackupFilesDir, "webdav-$key.bin"))
    }

    private fun writeBaseline(file: AtomicFile, data: ByteArray) {
        val stream = file.startWrite()
        try {
            stream.write(data)
            file.finishWrite(stream)
        } catch (error: Throwable) {
            file.failWrite(stream)
            throw error
        }
    }
}
