package com.metrolist.music.ui.component.listentogether

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class RoomFormattingTest {
    private val kolkata = ZoneId.of("Asia/Kolkata")
    private val newYork = ZoneId.of("America/New_York")

    private fun epoch(
        text: String,
        zone: ZoneId,
    ) = ZonedDateTime.parse("${text}[${zone.id}]").toInstant().toEpochMilli()

    @Test
    fun `busy reset at midnight UTC is tomorrow morning east of UTC`() {
        val now = epoch("2026-11-29T20:00:00+05:30", kolkata)
        val reset = epoch("2026-11-30T05:30:00+05:30", kolkata)

        assertEquals(RetryTime(reset, daysFromToday = 1), retryTime(reset, now, kolkata))
    }

    @Test
    fun `busy reset at midnight UTC is later today west of UTC`() {
        val now = epoch("2026-11-29T10:00:00-05:00", newYork)
        val reset = epoch("2026-11-29T19:00:00-05:00", newYork)

        assertEquals(0L, retryTime(reset, now, newYork).daysFromToday)
    }

    @Test
    fun `typed codes are upper-cased and stripped`() {
        assertEquals("ABC234", RoomCodeInput.sanitize(" abc-234 "))
        assertEquals("5LS4FF60", RoomCodeInput.sanitize("5ls4ff60xyz"))
    }

    @Test
    fun `pasted invite links become their code`() {
        assertEquals("ABC234", RoomCodeInput.sanitize("https://neuma-rooms.neuma.workers.dev/listen?code=abc234"))
        assertEquals("ABC234", RoomCodeInput.fromClipboard("neuma://listen?code=abc234"))
        assertEquals("ABC234", RoomCodeInput.fromClipboard(" abc234 "))
        assertNull(RoomCodeInput.fromClipboard("hello world"))
    }

    @Test
    fun `codes are grouped and spelled for reading aloud`() {
        assertEquals("ABC-234", RoomCodeInput.display("ABC234"))
        assertEquals("5LS4-FF60", RoomCodeInput.display("5LS4FF60"))
        assertEquals("A, B, C, 2, 3, 4", RoomCodeInput.spoken("ABC234"))
    }
}
