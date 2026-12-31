// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.di

import javax.inject.Qualifier

/** Qualifies the DataStore holding Keystore-encrypted secrets (Audiobookshelf password). */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class SecretsDataStore
