/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.paxsenix

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackendCooldownTest {

    private var now = 1_000L
    private val cooldown = BackendCooldown(durationMs = 60_000L, clock = { now })

    @Test
    fun `inactive until tripped`() {
        assertFalse(cooldown.isActive())
    }

    @Test
    fun `active for the cooldown window after a trip`() {
        cooldown.trip()
        now += 59_999L
        assertTrue(cooldown.isActive())
    }

    @Test
    fun `expires after the window`() {
        cooldown.trip()
        now += 60_000L
        assertFalse(cooldown.isActive())
    }
}
