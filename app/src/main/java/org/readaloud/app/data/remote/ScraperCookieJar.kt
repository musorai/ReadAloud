// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote

import java.util.concurrent.ConcurrentHashMap
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl

/**
 * Thread-safe cookie jar for the scraper clients (review remediation F5.5,
 * findings H28/B21): cookies are persisted per host, expired entries are
 * dropped on load, and each CLIENT owns its own instance - so
 * `clear()`/invalidation on one site can never wipe the other site's
 * DDoS-Guard cookies (the two sites sit behind separate DDoS-Guard edge
 * sessions; akniga's token flow and Knigavuhe's challenge cookies are
 * independent).
 *
 * The store is a [ConcurrentHashMap] and each per-host list is replaced
 * atomically on write (copy-on-write), so a concurrent reader always sees a
 * consistent snapshot; OkHttp may call this from several request threads at
 * once (the Knigavuhe validation batch runs five in parallel).
 */
class ScraperCookieJar : CookieJar {

    private val store = ConcurrentHashMap<String, List<Cookie>>()

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        store.compute(url.host) { _, current ->
            val kept = current.orEmpty().filter { old ->
                cookies.none { it.name == old.name }
            }
            kept + cookies
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> =
        store[url.host].orEmpty().filter { it.expiresAt > System.currentTimeMillis() }

    /** Drops EVERY persisted cookie for THIS jar only (per-site isolation). */
    fun clear() {
        store.clear()
    }
}
