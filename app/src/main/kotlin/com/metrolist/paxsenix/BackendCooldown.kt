/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.paxsenix

/**
 * Remembers that a backend failed so callers can skip it for a while instead of waiting on
 * it again for every request.
 */
internal class BackendCooldown(
    private val durationMs: Long,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    @Volatile
    private var activeUntilMs = 0L

    fun trip() {
        activeUntilMs = clock() + durationMs
    }

    fun isActive(): Boolean = clock() < activeUntilMs
}
