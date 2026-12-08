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
}
