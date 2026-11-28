/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import androidx.media3.common.Player
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayingStateTest {

    @Test
    fun `ready or buffering with play requested counts as playing`() {
        assertTrue(isPlayingState(Player.STATE_READY, playWhenReady = true))
        assertTrue(isPlayingState(Player.STATE_BUFFERING, playWhenReady = true))
    }

    @Test
    fun `paused is not playing`() {
        assertFalse(isPlayingState(Player.STATE_READY, playWhenReady = false))
    }

    @Test
    fun `ended is not playing`() {
        assertFalse(isPlayingState(Player.STATE_ENDED, playWhenReady = true))
    }

    @Test
    fun `idle after an error is not playing even though play was requested`() {
        // A failed load leaves playWhenReady set; the UI showed a pause button while offline.
        assertFalse(isPlayingState(Player.STATE_IDLE, playWhenReady = true))
    }
}
