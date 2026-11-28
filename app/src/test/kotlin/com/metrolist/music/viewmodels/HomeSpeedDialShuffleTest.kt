package com.metrolist.music.viewmodels

import com.metrolist.innertube.models.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeSpeedDialShuffleTest {
    @Test
    fun `shuffle keeps pinned items first and in order`() {
        val pinned = listOf(song("p1"), song("p2"))
        val home = (1..40).map { song("h$it") }

        val result = buildSpeedDialItems(pinned, emptyList(), emptyList(), home, shuffleSeed = 7L)

        assertEquals(pinned, result.take(2))
        assertEquals(27, result.size)
        assertEquals(result.map { it.id }.distinct(), result.map { it.id })
    }

    @Test
    fun `same seed gives same order and different seeds can differ`() {
        val home = (1..40).map { song("h$it") }
        val a = buildSpeedDialItems(emptyList(), emptyList(), emptyList(), home, 1L)
        val b = buildSpeedDialItems(emptyList(), emptyList(), emptyList(), home, 1L)
        val c = buildSpeedDialItems(emptyList(), emptyList(), emptyList(), home, 2L)
        assertEquals(a, b)
        assertTrue(a != c)
    }

    private fun song(id: String) = SongItem(id = id, title = id, artists = emptyList(), thumbnail = "")
}
