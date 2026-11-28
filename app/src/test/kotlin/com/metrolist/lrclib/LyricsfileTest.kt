package com.metrolist.lrclib

import com.metrolist.lrclib.models.Track
import com.metrolist.lrclib.models.withWordSyncedLyrics
import com.metrolist.music.lyrics.LyricsUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LyricsfileTest {
    // Reduced from LRCLIB record 8277104; words carry no end_ms, so ends come from the next word or line.
    private val lyricsfile =
        """
        version: '1.0'
        metadata:
          title: Blinding Lights
          artist: The Weeknd
          duration_ms: 200000
          instrumental: false
        lines:
        - text: I've been tryna call
          start_ms: 27100
          end_ms: 28198
          words:
          - text: 'I''ve '
            start_ms: 27139
          - text: 'been '
            start_ms: 27528
          - text: 'tryna '
            start_ms: 27819
          - text: call
            start_ms: 28130
        - text: Line only
          start_ms: 29000
          end_ms: 30000
        - text: Hello world
          start_ms: 31000
          words:
          - text: Hello
            start_ms: 31000
          - text: ' '
            start_ms: 31400
          - text: world
            start_ms: 31500
            end_ms: 32000
        """.trimIndent()

    @Test
    fun `converts word timings to rich sync lrc`() {
        val lrc = lyricsfileToLrc(lyricsfile)!!
        val lines = lrc.lines()
        assertEquals(
            "[00:27.100]<00:27.139>I've <00:27.528>been <00:27.819>tryna <00:28.130>call<00:28.198>",
            lines[0],
        )
        assertEquals("[00:29.000]Line only", lines[1])
        assertEquals("[00:31.000]<00:31.000>Hello <00:31.500>world<00:32.000>", lines[2])
    }

    @Test
    fun `converted lrc renders as word synced entries`() {
        val parsed = LyricsUtils.parseLyrics(lyricsfileToLrc(lyricsfile)!!)
        val first = parsed[0]
        assertEquals(27_100L, first.time)
        val words = first.words!!
        assertEquals(listOf("I've", "been", "tryna", "call"), words.map { it.text })
        assertEquals(27.528, words[1].startTime, 0.001)
        assertEquals(28.198, words.last().endTime, 0.001)
        assertTrue(words.dropLast(1).all { it.hasTrailingSpace })
        assertNull(parsed[1].words)
        assertEquals("Line only", parsed[1].text)
    }

    @Test
    fun `unknown version and invalid documents are rejected`() {
        assertNull(lyricsfileToLrc(lyricsfile.replace("version: '1.0'", "version: '2.0'")))
        assertNull(lyricsfileToLrc(lyricsfile.replace("instrumental: false", "instrumental: true")))
    }

    @Test
    fun `lyricsfile only candidate gets synced lyrics`() {
        val track =
            Track(
                id = 1,
                trackName = "Blinding Lights",
                artistName = "The Weeknd",
                duration = 200.0,
                plainLyrics = null,
                syncedLyrics = null,
                hasWordSync = true,
                lyricsfile = lyricsfile,
            ).withWordSyncedLyrics()
        assertTrue(track.syncedLyrics!!.startsWith("[00:27.100]<00:27.139>"))
    }

    @Test
    fun `broken lyricsfile falls back to line synced lyrics`() {
        val track =
            Track(
                id = 1,
                trackName = "t",
                artistName = "a",
                duration = 10.0,
                plainLyrics = "plain",
                syncedLyrics = "[00:01.00]Legacy line",
                hasWordSync = true,
                lyricsfile = "version: '2.0'\nlines: [",
            ).withWordSyncedLyrics()
        assertEquals("[00:01.00]Legacy line", track.syncedLyrics)
    }
}
