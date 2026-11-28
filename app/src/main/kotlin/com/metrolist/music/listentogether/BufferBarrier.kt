/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.listentogether

/**
 * Guest side of the server's buffer barrier: after a track change the guest loads the track
 * paused, reports BUFFER_READY and holds back the host's play/seek state until BUFFER_COMPLETE
 * arrives for that same track. Only a completed barrier, a track switch or an explicit [clear]
 * may release it; unrelated playback actions must leave it untouched.
 */
internal class BufferBarrier {
    var trackId: String? = null
        private set

    var pending: SyncStatePayload? = null
        private set

    private var completedTrackId: String? = null

    val isActive: Boolean get() = trackId != null

    fun begin(trackId: String) {
        this.trackId = trackId
        pending = null
        completedTrackId = null
    }

    fun updatePending(transform: (SyncStatePayload?) -> SyncStatePayload) {
        if (trackId == null) return
        pending = transform(pending)
    }

    /** Returns true when [trackId] matches the track this barrier is waiting for. */
    fun markComplete(trackId: String): Boolean {
        if (trackId != this.trackId) return false
        completedTrackId = trackId
        return true
    }

    /** Hands out the held state once BUFFER_COMPLETE arrived for its track, and resets the barrier. */
    fun releaseIfReady(): SyncStatePayload? {
        val state = pending ?: return null
        val target = state.currentTrackOrNull?.id ?: trackId ?: return null
        if (completedTrackId != target) return null
        clear()
        return state
    }

    fun clear() {
        trackId = null
        pending = null
        completedTrackId = null
    }
}
