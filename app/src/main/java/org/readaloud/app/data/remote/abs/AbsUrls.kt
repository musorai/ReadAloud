// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.abs

/**
 * Base-URL normalisation for the user-entered Audiobookshelf address (plan F3.3,
 * decision D6, review finding A15). Shared by [AbsClient.normalize] (the request
 * path) and [AbsHostHolder] (the matcher path), so both derive the same form.
 *
 * Rules:
 * - the scheme check is case-insensitive ("HTTP://Host" is a scheme);
 * - a NEW entry without a scheme defaults to `https://`; the unencrypted
 *   fallback is offered by the connect flow after a TLS failure;
 * - a stored entry without a scheme is migrated once to `http://` (that is what
 *   it resolved to before), which keeps existing users signed in;
 * - the result always carries a trailing slash, so path appends are safe.
 */
internal object AbsUrls {

    /** True when the string already names a scheme, case-insensitively. */
    fun hasScheme(url: String): Boolean {
        val lowered = url.trim().lowercase()
        return lowered.startsWith("http://") || lowered.startsWith("https://")
    }

    fun normalize(url: String): String {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return ""
        val withScheme = if (hasScheme(trimmed)) trimmed else "https://$trimmed"
        return withTrailingSlash(withScheme)
    }

    /**
     * Forces the plain-HTTP scheme (the confirmed "Connect without encryption?"
     * fallback, D6). An existing scheme is stripped first, so this works for a
     * scheme-less entry as well as for an https one the TLS handshake failed on.
     */
    fun withHttpScheme(url: String): String {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return ""
        val withoutScheme = trimmed.replaceFirst(Regex("(?i)^https?://"), "")
        return withTrailingSlash("http://$withoutScheme")
    }

    private fun withTrailingSlash(url: String): String =
        if (url.endsWith("/")) url else "$url/"

    /**
     * M3: percent-encodes a server-provided id/ino for use as ONE URL path
     * segment (`/api/items/{id}/file/{ino}`). Plain numeric inodes — every
     * recorded value so far — stay BYTE-IDENTICAL, so existing ids, chapters
     * and downloads do not change; anything else gets every character outside
     * the unreserved set percent-encoded (UTF-8, uppercase hex), dots
     * included, so a value like `..` or `a/b` can neither traverse nor split
     * the path.
     */
    fun encodePathSegment(value: String): String {
        if (value.matches(Regex("[0-9]+"))) return value
        return value.toByteArray(Charsets.UTF_8).joinToString("") { byte ->
            val c = byte.toInt().toChar()
            if (c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '-' || c == '_' || c == '~') {
                c.toString()
            } else {
                "%" + java.lang.String.format(java.util.Locale.US, "%02X", byte)
            }
        }
    }

    /**
     * M3: sanitizes a server-derived id for use as ONE LOCAL FILE NAME part
     * (`<chapterId>.mp3`, `<chapterId>.audio`). It replaces ONLY path
     * separators ('/', '\\'), NUL and other control characters with '_' —
     * everything else (':', spaces, Cyrillic in IA ids like
     * `identifier:Пролог.mp3`) stays byte-identical, so ids that already
     * worked keep their files and distinct ids cannot collide (review: the
     * first version folded any non-ASCII name to the same `____` string,
     * making chapter 2 resume from chapter 1's file). An exact "." or ".."
     * maps to "_".
     */
    fun sanitizeFileNamePart(value: String): String {
        val cleaned = buildString {
            for (c in value) {
                append(
                    when {
                        c == '/' || c == '\\' -> '_'
                        c < ' ' -> '_' // control characters, NUL included
                        else -> c
                    },
                )
            }
        }
        return if (cleaned == "." || cleaned == "..") "_" else cleaned
    }
}
