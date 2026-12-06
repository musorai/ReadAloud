package org.readaloud.app.data.remote.abs

import javax.inject.Qualifier

/** Qualifies the OkHttpClient dedicated to Audiobookshelf traffic (auth interceptor, no retry). */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class AbsQualified