package com.metrolist.music.utils

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class EntrySyncThrottleTest {
    private val cooldownMs = 30 * 60 * 1000L

    @Before
    fun setUp() = EntrySyncThrottle.reset()

    @Test
    fun firstEntrySyncs() {
        assertTrue(EntrySyncThrottle.tryAcquire("songs", nowMs = 1_000L))
    }

    @Test
    fun reentryWithinCooldownIsSkipped() {
        assertTrue(EntrySyncThrottle.tryAcquire("songs", nowMs = 1_000L))
        assertFalse(EntrySyncThrottle.tryAcquire("songs", nowMs = 1_000L + cooldownMs - 1))
    }

    @Test
    fun reentryAfterCooldownSyncsAgain() {
        assertTrue(EntrySyncThrottle.tryAcquire("songs", nowMs = 1_000L))
        assertTrue(EntrySyncThrottle.tryAcquire("songs", nowMs = 1_000L + cooldownMs))
    }

    @Test
    fun categoriesAreIndependent() {
        assertTrue(EntrySyncThrottle.tryAcquire("songs", nowMs = 1_000L))
        assertTrue(EntrySyncThrottle.tryAcquire("albums", nowMs = 1_001L))
    }
}
