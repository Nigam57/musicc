package com.metrolist.music.listentogether

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoomStateReducerTest {
    private val current = TrackInfo(id = "current", title = "Current", artist = "Artist", duration = 1L)
    private val next = TrackInfo(id = "next", title = "Next", artist = "Artist", duration = 1L)

    private val room =
        RoomState(
            roomCode = "ABC234",
            hostId = "host",
            users = listOf(UserInfo("host", "Host", true)),
            currentTrack = current,
            isPlaying = false,
            position = 100L,
            lastUpdate = 1_000L,
            queue = listOf(next),
            revision = 3L,
        )

    @Test
    fun `play stores the new anchor and revision`() {
        val updated =
            room.withPlaybackAction(
                PlaybackActionPayload(PlaybackActions.PLAY, trackId = "current", position = 5_000L, serverTime = 9_000L, revision = 4L),
            )

        assertTrue(updated.isPlaying)
        assertEquals(5_000L, updated.position)
        assertEquals(9_000L, updated.lastUpdate)
        assertEquals(4L, updated.revision)
    }

    @Test
    fun `stale revision never moves the room revision backwards`() {
        val updated = room.withPlaybackAction(PlaybackActionPayload(PlaybackActions.PAUSE, position = 0L, revision = 1L))

        assertFalse(updated.isPlaying)
        assertEquals(3L, updated.revision)
    }

    @Test
    fun `track change resets playback and takes the server queue`() {
        val updated =
            room.withPlaybackAction(
                PlaybackActionPayload(PlaybackActions.CHANGE_TRACK, trackInfo = next, queue = emptyList(), revision = 5L),
            )

        assertEquals("next", updated.currentTrackOrNull?.id)
        assertFalse(updated.isPlaying)
        assertEquals(0L, updated.position)
        assertTrue(updated.queue.isEmpty())
    }

    @Test
    fun `legacy queue edits without a revision are applied locally`() {
        val added = room.withPlaybackAction(PlaybackActionPayload(PlaybackActions.QUEUE_ADD, trackInfo = current, insertNext = true))
        assertEquals(listOf("current", "next"), added.queue.map { it.id })

        val removed = added.withPlaybackAction(PlaybackActionPayload(PlaybackActions.QUEUE_REMOVE, trackId = "next"))
        assertEquals(listOf("current"), removed.queue.map { it.id })

        val cleared = removed.withPlaybackAction(PlaybackActionPayload(PlaybackActions.QUEUE_CLEAR))
        assertTrue(cleared.queue.isEmpty())
        assertNull(cleared.queue.firstOrNull())
    }

    @Test
    fun `volume is clamped`() {
        assertEquals(1f, room.withPlaybackAction(PlaybackActionPayload(PlaybackActions.SET_VOLUME, volume = 3f)).volume, 0f)
    }
}
