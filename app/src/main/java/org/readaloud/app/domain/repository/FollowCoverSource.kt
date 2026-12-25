package org.readaloud.app.domain.repository

import org.readaloud.app.domain.model.UpdateEvent

interface FollowCoverSource {
    suspend fun coverUrlsFor(events: List<UpdateEvent>): Map<String, String?>
}
