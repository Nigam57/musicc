package com.metrolist.music.listentogether

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueSyncTest {
    @Test
    fun upcomingQueueNeverReplacesCurrentTrack() {
        val current = TrackInfo(id = "current", title = "Current", artist = "Artist", duration = 1L)
        val suggested = TrackInfo(id = "suggested", title = "Suggested", artist = "Artist", duration = 1L)
        val later = TrackInfo(id = "later", title = "Later", artist = "Artist", duration = 1L)

        val queue = canonicalPlaybackQueue(current, listOf(suggested, later))

        assertEquals(listOf("current", "suggested", "later"), queue.map { it.id })
    }

    @Test
    fun canonicalQueueRemovesCurrentAndDuplicateUpcomingEntries() {
        val current = TrackInfo(id = "current", title = "Current", artist = "Artist", duration = 1L)
        val next = TrackInfo(id = "next", title = "Next", artist = "Artist", duration = 1L)

        val queue = canonicalPlaybackQueue(current, listOf(current, next, next))

        assertEquals(listOf("current", "next"), queue.map { it.id })
    }

    @Test
    fun outgoingQueueExcludesPlaybackHistoryAndCurrentItem() {
        val queue = listOf("played", "current", "suggested", "later")

        assertEquals(listOf("suggested", "later"), upcomingQueueItems(queue, currentIndex = 1))
        assertEquals(emptyList<String>(), upcomingQueueItems(queue, currentIndex = -1))
    }

    @Test
    fun `queue already carried by a track change is not sent again`() {
        val next = TrackInfo(id = "next", title = "Next", artist = "Artist", duration = 1L)
        val tracker = SentQueueTracker()

        assertTrue(tracker.differsFromLastSent("Mix", listOf(next)))
        tracker.markSent("Mix", listOf(next))
        assertFalse(tracker.differsFromLastSent("Mix", listOf(TrackInfo(id = "next", title = "Next", artist = "Artist", duration = 1L))))
    }

    @Test
    fun `changed queue or title is sent, and a cleared tracker sends again`() {
        val next = TrackInfo(id = "next", title = "Next", artist = "Artist", duration = 1L)
        val later = TrackInfo(id = "later", title = "Later", artist = "Artist", duration = 1L)
        val tracker = SentQueueTracker()
        tracker.markSent("Mix", listOf(next))

        assertTrue(tracker.differsFromLastSent("Mix", listOf(next, later)))
        assertTrue(tracker.differsFromLastSent("Other", listOf(next)))
        assertTrue(tracker.differsFromLastSent("Mix", emptyList()))

        tracker.clear()
        assertTrue(tracker.differsFromLastSent("Mix", listOf(next)))
    }
}
