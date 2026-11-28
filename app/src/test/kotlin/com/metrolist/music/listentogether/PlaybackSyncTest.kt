package com.metrolist.music.listentogether

import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackSyncTest {
    @Test
    fun `small drift needs no correction`() {
        listOf(0L, 1L, -50L, SOFT_SYNC_THRESHOLD_MS).forEach { drift ->
            assertEquals(DriftCorrection.None, driftCorrectionFor(drift))
        }
    }

    @Test
    fun `moderate drift adjusts speed toward the host`() {
        assertEquals(DriftCorrection.Soft(1f + DRIFT_CORRECTION_SPEED), driftCorrectionFor(51L))
        assertEquals(DriftCorrection.Soft(1f + DRIFT_CORRECTION_SPEED), driftCorrectionFor(HARD_SYNC_THRESHOLD_MS - 1))
        assertEquals(DriftCorrection.Soft(1f - DRIFT_CORRECTION_SPEED), driftCorrectionFor(-51L))
        assertEquals(DriftCorrection.Soft(1f - DRIFT_CORRECTION_SPEED), driftCorrectionFor(-(HARD_SYNC_THRESHOLD_MS - 1)))
    }

    @Test
    fun `drift beyond the hard threshold seeks`() {
        assertEquals(DriftCorrection.Hard, driftCorrectionFor(HARD_SYNC_THRESHOLD_MS))
        assertEquals(DriftCorrection.Hard, driftCorrectionFor(-HARD_SYNC_THRESHOLD_MS))
        assertEquals(DriftCorrection.Hard, driftCorrectionFor(10_000L))
    }

    @Test
    fun `anchor target follows the server clock`() {
        var elapsedRealtime = 1_120L
        val clock = ServerClock { elapsedRealtime }
        clock.recordPong(clientTime = 1_000L, serverReceiveTime = 10_000L, serverSendTime = 10_010L)

        // Anchor: position 500 at server time 10_000; the server clock now reads 10_065.
        val target = clock.positionAt(500L, 10_000L, isPlaying = true)
        assertEquals(565L, target)
        assertEquals(DriftCorrection.None, driftCorrectionFor(target - 540L))
        assertEquals(DriftCorrection.Soft(1f + DRIFT_CORRECTION_SPEED), driftCorrectionFor(target - 400L))

        elapsedRealtime += 1_000L
        assertEquals(DriftCorrection.Hard, driftCorrectionFor(clock.positionAt(500L, 10_000L, isPlaying = true) - 540L))
    }

    @Test
    fun `host refreshes its anchor at most once per interval while playing`() {
        assertEquals(120_000L, ANCHOR_REFRESH_INTERVAL_MS)
        assertFalse(shouldRefreshAnchor(nowMs = 119_999L, lastAnchorSentAtMs = 0L, isPlaying = true))
        assertTrue(shouldRefreshAnchor(nowMs = ANCHOR_REFRESH_INTERVAL_MS, lastAnchorSentAtMs = 0L, isPlaying = true))
        assertFalse(shouldRefreshAnchor(nowMs = 10 * ANCHOR_REFRESH_INTERVAL_MS, lastAnchorSentAtMs = 0L, isPlaying = false))
    }

    @Test
    fun `guests may not control playback through the media session`() {
        listOf(
            Player.COMMAND_PLAY_PAUSE,
            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_SET_MEDIA_ITEM,
        ).forEach { assertTrue(isGuestBlockedPlayerCommand(it)) }
        listOf(
            Player.COMMAND_SET_VOLUME,
            Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS,
            Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
            Player.COMMAND_PREPARE,
        ).forEach { assertFalse(isGuestBlockedPlayerCommand(it)) }
    }

    @Test
    fun `catch-up waits until the player is ready and the clock is synced`() {
        assertNull(catchUpCorrection(1_000L, 10_000L, serverNow = 10_500L, localPosition = 1_000L, playerReady = false))
        assertNull(catchUpCorrection(1_000L, 10_000L, serverNow = null, localPosition = 1_000L, playerReady = true))
        assertNull(catchUpCorrection(1_000L, anchorServerTime = 0L, serverNow = 10_500L, localPosition = 1_000L, playerReady = true))
    }

    @Test
    fun `catch-up corrects the lag left by loading the initial room state`() {
        // Anchor: 1_000 ms at server time 10_000; the guest is ready 2_000 ms later, so the host is at 3_000 ms.
        assertEquals(3_000L, anchorTargetPosition(1_000L, 10_000L, serverNow = 12_000L))
        assertEquals(
            DriftCorrection.Soft(1f + DRIFT_CORRECTION_SPEED),
            catchUpCorrection(1_000L, 10_000L, serverNow = 12_000L, localPosition = 2_500L, playerReady = true),
        )
        assertEquals(
            DriftCorrection.Hard,
            catchUpCorrection(1_000L, 10_000L, serverNow = 12_000L, localPosition = 2_000L, playerReady = true),
        )
        assertEquals(
            DriftCorrection.None,
            catchUpCorrection(1_000L, 10_000L, serverNow = 12_000L, localPosition = 2_980L, playerReady = true),
        )
    }

    @Test
    fun `anchor target never runs backwards for a server clock behind the anchor`() {
        assertEquals(1_000L, anchorTargetPosition(1_000L, 10_000L, serverNow = 9_900L))
    }

    @Test
    fun `clock is re-measured every fifteen minutes`() {
        assertEquals(15 * 60 * 1000L, CLOCK_SYNC_INTERVAL_MS)
        assertFalse(isClockSyncDue(nowMs = CLOCK_SYNC_INTERVAL_MS - 1, lastPingAtMs = 0L))
        assertTrue(isClockSyncDue(nowMs = CLOCK_SYNC_INTERVAL_MS, lastPingAtMs = 0L))
        // Wake-lock renewals every 5 minutes only ping on every third tick.
        val renewal = 5 * 60 * 1000L
        assertEquals(listOf(false, false, true), (1..3).map { isClockSyncDue(nowMs = it * renewal, lastPingAtMs = 0L) })
    }
}
