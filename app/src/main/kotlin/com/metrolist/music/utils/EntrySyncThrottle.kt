/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import android.os.SystemClock
import com.metrolist.music.constants.SYNC_COOLDOWN
import java.util.concurrent.ConcurrentHashMap

/**
 * Throttles the YouTube sync that library sub-screens trigger on every entry, using the same
 * cooldown as the main library auto sync. State is in-memory per process.
 */
object EntrySyncThrottle {
    private const val COOLDOWN_MS = SYNC_COOLDOWN * 1000L

    private val lastSyncAtMs = ConcurrentHashMap<String, Long>()

    /** Returns true (and records the attempt) if [category] has not synced within the cooldown. */
    fun tryAcquire(
        category: String,
        nowMs: Long = SystemClock.elapsedRealtime(),
    ): Boolean {
        var acquired = false
        lastSyncAtMs.compute(category) { _, last ->
            if (last == null || nowMs - last >= COOLDOWN_MS) {
                acquired = true
                nowMs
            } else {
                last
            }
        }
        return acquired
    }

    internal fun reset() = lastSyncAtMs.clear()
}
