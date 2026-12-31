// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.akniga

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonPrimitive
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
internal data class AknigaResBlob(
    val ct: String,
    val iv: String? = null,
    val s: String,
)

/**
 * Decrypts akniga.org's `res` URL blob (see docs/akniga-token-flow.md).
 *
 * Algorithm reverse-engineered from the site's obfuscated player JS and verified
 * against live data on 2026-12-05:
 *
 * 1. res is a JSON string: {"ct": base64, "iv": hex, "s": hex salt}
 * 2. CryptoJS OpenSSL EvpKDF (MD5, 1 iteration) over the passphrase + salt:
 *      D1 = MD5(pass || salt)
 *      D2 = MD5(D1 || pass || salt)
 *      D3 = MD5(D2 || pass || salt)
 *    key = D1||D2 (AES-256), iv = D3
 * 3. AES-256-CBC/PKCS7 decrypt of base64(ct)
 * 4. plaintext is a JSON string containing the audio URL
 *
 * Passphrase candidates are constants from the site's cached player template JS;
 * they are tried in the order the site's own getHres() tries them. A site redeploy
 * can rotate them - callers must treat null as "fall back to browser".
 */
@Singleton
class AknigaCrypto @Inject constructor() {

    private val json = Json { ignoreUnknownKeys = true }

    /** Decrypted audio URL, or null when no candidate passphrase works. */
    fun decryptRes(resJson: String): String? {
        for (passphrase in PASSPHRASE_CANDIDATES) {
            val plaintext = tryDecrypt(resJson, passphrase) ?: continue
            // plaintext is a JSON string containing the URL; a plain string
            // without JSON structure falls back to itself. kotlinx.serialization
            // throws SerializationException, an IllegalArgumentException.
            val url = try {
                json.parseToJsonElement(plaintext).jsonPrimitive.content
            } catch (_: IllegalArgumentException) {
                plaintext
            }
            if (url.startsWith("http")) return url
        }
        return null
    }

    private fun tryDecrypt(resJson: String, passphrase: String): String? = try {
        val blob = json.decodeFromString<AknigaResBlob>(resJson)
        val ct = Base64.getDecoder().decode(blob.ct)
        val salt = hexToBytes(blob.s)
        val pass = passphrase.toByteArray(Charsets.UTF_8)

        val md = MessageDigest.getInstance("MD5")
        val d1 = md.digest(pass + salt)
        val d2 = md.digest(d1 + pass + salt)
        val d3 = md.digest(d2 + pass + salt)
        val key = d1 + d2 // 32 bytes -> AES-256

        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(d3))
        String(cipher.doFinal(ct), Charsets.UTF_8)
    } catch (e: Exception) {
        null
    }

    private fun hexToBytes(hex: String): ByteArray {
        require(hex.length % 2 == 0) { "hex string must have even length" }
        return ByteArray(hex.length / 2) { i ->
            hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    private companion object {
        // Order mirrors the site player's plh.getHres() candidate list
        // (decoded from the obfuscated block; see docs/akniga-token-flow.md)
        val PASSPHRASE_CANDIDATES = listOf(
            "5Z7EGM9MaLvAlAWi69U4fzW4",
            "ymXEKzvUkuo5G03.1C159BD535E9793",
            "EKxtcg46V",
        )
    }
}