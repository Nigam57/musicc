/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.models.PersistQueue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaybackResumptionTest {

    private fun song(id: String) = MediaMetadata(id = id, title = id, artists = emptyList(), duration = 180)

    private fun queue(
        items: List<MediaMetadata>,
        index: Int,
        position: Long,
    ) = PersistQueue(title = null, items = items, mediaItemIndex = index, position = position)

    @Test
    fun `nothing to resume without a saved queue`() {
        assertNull(resumePointFrom(null))
        assertNull(resumePointFrom(queue(emptyList(), index = 0, position = 0)))
    }

    @Test
    fun `resumes the saved song at the saved position`() {
        val items = listOf(song("a"), song("b"), song("c"))

        val point = resumePointFrom(queue(items, index = 1, position = 64_533))!!

        assertEquals(items, point.items)
        assertEquals(1, point.startIndex)
        assertEquals(64_533L, point.startPositionMs)
    }

    @Test
    fun `out-of-range index and negative position are clamped`() {
        val items = listOf(song("a"), song("b"))

        val point = resumePointFrom(queue(items, index = 7, position = -5))!!

        assertEquals(1, point.startIndex)
        assertEquals(0L, point.startPositionMs)
    }
}
