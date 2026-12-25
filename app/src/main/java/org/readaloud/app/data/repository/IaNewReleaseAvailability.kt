package org.readaloud.app.data.repository

import javax.inject.Inject

/** Whether Internet Archive has manifest-approved collections for its release feed. */
interface IaNewReleaseAvailability {
    fun hasApprovedCollections(): Boolean
}

class DefaultIaNewReleaseAvailability @Inject constructor(
    private val iaRepository: InternetArchiveBookRepository,
) : IaNewReleaseAvailability {
    override fun hasApprovedCollections(): Boolean =
        iaRepository.hasApprovedNewReleaseCollections()
}
