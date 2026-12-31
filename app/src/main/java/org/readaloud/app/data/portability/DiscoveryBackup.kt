// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.portability

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

@Serializable
data class PortableRecord(val version: Long, val value: JsonElement?)

@Serializable
data class PortableSnapshot(val schema: Int = 1, val records: Map<String, PortableRecord> = emptyMap()) {
    fun update(values: Map<String, JsonElement>): PortableSnapshot {
        val next = (records.keys + values.keys).associateWith { key ->
            val old = records[key]
            val value = values[key]
            if (old != null && old.value == value) old
            else PortableRecord((old?.version ?: 0) + 1, value)
        }
        return PortableSnapshot(records = next)
    }

    fun values(): Map<String, JsonElement> = records.mapNotNull { (key, record) ->
        record.value?.let { key to it }
    }.toMap()
}

data class PortableConflict(val key: String, val local: PortableRecord?, val remote: PortableRecord?)

data class PortableMerge(
    val merged: PortableSnapshot,
    val conflicts: List<PortableConflict>,
) {
    fun resolved(useRemote: Map<String, Boolean>): PortableSnapshot {
        require(conflicts.all { it.key in useRemote })
        val choices = conflicts.mapNotNull { conflict ->
            val chosen = if (useRemote.getValue(conflict.key)) conflict.remote else conflict.local
            val version = maxOf(conflict.local?.version ?: 0, conflict.remote?.version ?: 0) + 1
            conflict.key to PortableRecord(version, chosen?.value)
        }.toMap()
        return PortableSnapshot(records = merged.records + choices)
    }
}

/** Three-way merge compares content against the last acknowledged version; positions use their edit time. */
fun mergePortable(base: PortableSnapshot, local: PortableSnapshot, remote: PortableSnapshot): PortableMerge {
    val merged = linkedMapOf<String, PortableRecord>()
    val conflicts = mutableListOf<PortableConflict>()
    for (key in local.records.keys + remote.records.keys) {
        val left = local.records[key]
        val right = remote.records[key]
        val old = base.records[key]
        val positionChoice = if (left != null && right != null) newerPosition(key, left, right) else null
        val choice = when {
            left == null -> right
            right == null -> left
            left.value == right.value -> if (left.version >= right.version) left else right
            positionChoice != null -> positionChoice
            old != null && left.value == old.value -> right
            old != null && right.value == old.value -> left
            else -> {
                conflicts += PortableConflict(key, left, right)
                null
            }
        }
        if (choice != null) merged[key] = choice
    }
    return PortableMerge(PortableSnapshot(records = merged), conflicts)
}

private fun newerPosition(key: String, local: PortableRecord, remote: PortableRecord): PortableRecord? {
    if (!key.startsWith("position|")) return null
    val localUpdatedAt = local.positionUpdatedAt() ?: return null
    val remoteUpdatedAt = remote.positionUpdatedAt() ?: return null
    return when {
        localUpdatedAt > remoteUpdatedAt -> local
        remoteUpdatedAt > localUpdatedAt -> remote
        else -> null
    }
}

private fun PortableRecord.positionUpdatedAt(): Long? =
    (((value as? JsonObject)?.get("position") as? JsonObject)?.get("updatedAt") as? JsonPrimitive)?.longOrNull

/** Password-protected envelope. The fixed header is authenticated alongside the snapshot. */
object DiscoveryBackup {
    private const val MAX_BYTES = 24 * 1024 * 1024
    private const val SALT_BYTES = 16
    private const val NONCE_BYTES = 12
    private const val TAG_BYTES = 16
    private const val ITERATIONS = 600_000
    private val magic = byteArrayOf(0x52, 0x41, 0x4C, 0x44, 0x01)
    private val random = SecureRandom()

    fun encrypt(snapshot: PortableSnapshot, password: CharArray): ByteArray {
        require(password.size in 12..512)
        validate(snapshot)
        val plaintext = Json.encodeToString(snapshot).toByteArray(Charsets.UTF_8)
        try {
            require(plaintext.size <= MAX_BYTES - magic.size - SALT_BYTES - NONCE_BYTES - TAG_BYTES)
            val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
            val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
            val header = magic + salt + nonce
            return header + cipher(Cipher.ENCRYPT_MODE, password, salt, nonce, header).doFinal(plaintext)
        } finally {
            plaintext.fill(0)
        }
    }

    fun decrypt(encrypted: ByteArray, password: CharArray): PortableSnapshot {
        require(password.size in 12..512)
        val headerSize = magic.size + SALT_BYTES + NONCE_BYTES
        require(encrypted.size in (headerSize + TAG_BYTES)..MAX_BYTES)
        require(encrypted.copyOfRange(0, magic.size).contentEquals(magic))
        val salt = encrypted.copyOfRange(magic.size, magic.size + SALT_BYTES)
        val nonce = encrypted.copyOfRange(magic.size + SALT_BYTES, headerSize)
        val plaintext = cipher(Cipher.DECRYPT_MODE, password, salt, nonce, encrypted.copyOfRange(0, headerSize))
            .doFinal(encrypted, headerSize, encrypted.size - headerSize)
        return try {
            Json.decodeFromString<PortableSnapshot>(plaintext.decodeToString(throwOnInvalidSequence = true)).also(::validate)
        } finally {
            plaintext.fill(0)
        }
    }

    fun read(input: InputStream): ByteArray {
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(16_384)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            require(bytes.size() + count <= MAX_BYTES)
            bytes.write(buffer, 0, count)
        }
        return bytes.toByteArray()
    }

    private fun validate(snapshot: PortableSnapshot) {
        require(snapshot.schema == 1 && snapshot.records.size <= 50_000)
        require(snapshot.records.all { (key, record) -> key.length in 2..100_000 && record.version in 1..1_000_000_000 })
    }

    private fun cipher(mode: Int, password: CharArray, salt: ByteArray, nonce: ByteArray, header: ByteArray): Cipher {
        val spec = PBEKeySpec(password, salt, ITERATIONS, 256)
        val key = try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
        return try {
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BYTES * 8, nonce))
                updateAAD(header)
            }
        } finally {
            key.fill(0)
        }
    }
}
