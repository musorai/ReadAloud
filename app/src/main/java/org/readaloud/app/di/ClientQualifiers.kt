// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.di

import javax.inject.Qualifier

/**
 * Qualifies the OkHttpClient for the JSON catalogue APIs (LibriVox, Internet
 * Archive, Open Library): RetryInterceptor, the ReadAloud User-Agent, logging
 * in debug builds, and a per-call timeout set by an interceptor. Derived from
 * the bare base client (review remediation F6.6).
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ApiQualified

/**
 * Qualifies the OkHttpClient for audio downloads and copy staging: the
 * ReadAloud User-Agent only - no retry (a resumed Range request must not be
 * resent from byte 0 by an interceptor) and no call timeout (OkHttp's call
 * timeout covers reading the whole body, and an audiobook body is allowed to
 * take as long as it takes). Derived from the bare base client (F6.6).
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class DownloadQualified
