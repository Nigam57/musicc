package com.metrolist.music.listentogether

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class DailyLimitPolicyTest {
    private fun epochMs(iso: String) = Instant.parse(iso).toEpochMilli()

    @Test
    fun `recognises Cloudflare daily limit responses`() {
        assertTrue(DailyLimitPolicy.isDailyLimitResponse(429, null))
        assertTrue(DailyLimitPolicy.isDailyLimitResponse(503, ""))
        assertTrue(DailyLimitPolicy.isDailyLimitResponse(500, "<title>Error 1027</title>"))
        assertFalse(DailyLimitPolicy.isDailyLimitResponse(404, "not found"))
        assertFalse(DailyLimitPolicy.isDailyLimitResponse(null, null))
    }

    @Test
    fun `busy lasts until the next midnight UTC`() {
        assertEquals(epochMs("2026-11-30T00:00:00Z"), DailyLimitPolicy.nextResetEpochMs(epochMs("2026-11-29T00:00:01Z")))
        assertEquals(epochMs("2026-11-30T00:00:00Z"), DailyLimitPolicy.nextResetEpochMs(epochMs("2026-11-29T23:59:59.999Z")))
        // Exactly at the reset the budget was just renewed, so the next refusal waits a full day.
        assertEquals(epochMs("2026-12-01T00:00:00Z"), DailyLimitPolicy.nextResetEpochMs(epochMs("2026-11-30T00:00:00Z")))
        assertEquals(epochMs("2027-01-01T00:00:00Z"), DailyLimitPolicy.nextResetEpochMs(epochMs("2026-12-31T18:00:00Z")))
    }

    @Test
    fun `busy state expires at the retry time`() {
        val busy = ListenTogetherAvailability.Busy(retryAtEpochMs = 1_000L)

        assertTrue(DailyLimitPolicy.isStillBusy(busy, nowEpochMs = 999L))
        assertFalse(DailyLimitPolicy.isStillBusy(busy, nowEpochMs = 1_000L))
        assertFalse(DailyLimitPolicy.isStillBusy(ListenTogetherAvailability.Available, nowEpochMs = 0L))
    }
}
