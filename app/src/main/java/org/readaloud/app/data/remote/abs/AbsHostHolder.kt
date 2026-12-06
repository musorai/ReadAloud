package org.readaloud.app.data.remote.abs

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Host of the configured Audiobookshelf server. The auth interceptor and the
 * download worker only attach the Bearer header to requests aimed at this host,
 * so the token never leaks to LibriVox/archive.org/akniga.
 */
@Singleton
class AbsHostHolder @Inject constructor() {
    private val _host = MutableStateFlow<String?>(null)
    val host = _host.asStateFlow()

    fun set(url: String?) {
        _host.value = url?.let { raw ->
            runCatching { java.net.URI(raw).host }.getOrNull()
                ?: runCatching { java.net.URI("http://$raw").host }.getOrNull()
        }
    }
}