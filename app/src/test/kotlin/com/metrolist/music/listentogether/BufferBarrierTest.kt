package com.metrolist.music.listentogether

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BufferBarrierTest {
    private val track = TrackInfo(id = "next", title = "Next", artist = "Artist", duration = 1L)

    private fun playState(position: Long) = SyncStatePayload(currentTrack = track, isPlaying = true, position = position, lastUpdate = 9_000L)

    @Test
    fun `held state is released only after buffer complete for the same track`() {
        val barrier = BufferBarrier()
        barrier.begin(track.id)
        barrier.updatePending { playState(position = 0L) }

        assertNull(barrier.releaseIfReady())
        assertFalse(barrier.markComplete("other"))
        assertNull(barrier.releaseIfReady())

        assertTrue(barrier.markComplete(track.id))
        val released = barrier.releaseIfReady()
        assertEquals(0L, released?.position)
        assertTrue(released?.isPlaying == true)
        assertFalse(barrier.isActive)
    }

    @Test
    fun `later host updates replace the held state without lifting the barrier`() {
        val barrier = BufferBarrier()
        barrier.begin(track.id)
        barrier.updatePending { playState(position = 0L) }
        // A PLAY arriving while guests still buffer, as after CHANGE_TRACK, must not cancel the barrier.
        barrier.updatePending { it!!.copy(position = 1_500L) }

        assertTrue(barrier.isActive)
        assertEquals(track.id, barrier.trackId)
        assertNull(barrier.releaseIfReady())

        barrier.markComplete(track.id)
        assertEquals(1_500L, barrier.releaseIfReady()?.position)
    }

    @Test
    fun `buffer complete before the state is stored is remembered`() {
        val barrier = BufferBarrier()
        barrier.begin(track.id)
        assertTrue(barrier.markComplete(track.id))
        assertNull(barrier.releaseIfReady())

        barrier.updatePending { it ?: playState(position = 200L) }
        assertEquals(200L, barrier.releaseIfReady()?.position)
    }

    @Test
    fun `a new track restarts the barrier`() {
        val barrier = BufferBarrier()
        barrier.begin("old")
        barrier.markComplete("old")
        barrier.begin(track.id)
        barrier.updatePending { playState(position = 0L) }

        assertNull(barrier.releaseIfReady())
        assertEquals(track.id, barrier.trackId)
    }

    @Test
    fun `inactive barrier ignores updates`() {
        val barrier = BufferBarrier()
        barrier.updatePending { playState(position = 0L) }

        assertNull(barrier.pending)
        assertFalse(barrier.markComplete(track.id))
    }
}
