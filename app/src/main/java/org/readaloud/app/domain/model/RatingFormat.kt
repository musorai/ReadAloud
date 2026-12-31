// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

import java.text.DateFormat
import java.util.Date
import java.util.Locale
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** True only for HTTPS URLs on the provider's own approved hosts. */
fun isValidProviderRatingUrl(providerId: String, url: String?): Boolean {
    val http = url?.toHttpUrlOrNull() ?: return false
    if (http.scheme != "https" || http.port != 443) return false
    if (http.username.isNotEmpty() || http.password.isNotEmpty()) return false

    val host = http.host.lowercase()
    return when (providerId) {
        ExternalProviderId.AUDIBLE.name ->
            host.isDomainOrSubdomain("audible.com") || host.isDomainOrSubdomain("audible.co.uk")
        ExternalProviderId.APPLE_BOOKS.name -> host == "books.apple.com"
        BookSource.LITRES.name -> host.isDomainOrSubdomain("litres.ru")
        BookSource.AKNINGA.name -> host.isDomainOrSubdomain("akniga.org")
        BookSource.KNIGAVUHE.name -> host.isDomainOrSubdomain("knigavuhe.org")
        ExternalProviderId.GOODREADS.name -> host == "goodreads.com" || host == "www.goodreads.com"
        else -> false
    }
}

fun formatEpochDateMedium(epochMs: Long, locale: Locale): String =
    DateFormat.getDateInstance(DateFormat.MEDIUM, locale).format(Date(epochMs))

private fun String.isDomainOrSubdomain(domain: String): Boolean =
    this == domain || endsWith(".$domain")
