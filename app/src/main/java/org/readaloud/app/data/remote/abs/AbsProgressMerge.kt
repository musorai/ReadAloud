package org.readaloud.app.data.remote.abs

/**
 * Merge rule for server-side resume (DESIGN.md): per book, the larger of local
 * and server position by playback timestamp; ties and missing timestamps prefer
 * the server. Pure so unit tests can exercise it (AbsProgressMergeTest).
 */
fun mergeStartPosition(localMs: Long?, server: AbsProgress?): Long? {
    if (server == null || server.currentTime <= 0 || server.isFinished) return localMs
    val serverMs = (server.currentTime * 1000).toLong()
    val local = localMs ?: -1L
    return if (serverMs >= local) serverMs else local
}