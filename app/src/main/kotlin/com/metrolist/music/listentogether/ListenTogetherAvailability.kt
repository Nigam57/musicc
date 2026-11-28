/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.listentogether

import android.content.Context
import android.text.format.DateFormat
import com.metrolist.music.R
import java.time.Instant
import java.time.ZoneOffset
import java.util.Date

sealed interface ListenTogetherAvailability {
    data object Available : ListenTogetherAvailability

    /** The server refused new connections (Cloudflare daily request budget spent); retry after [retryAtEpochMs]. */
    data class Busy(
        val retryAtEpochMs: Long,
    ) : ListenTogetherAvailability
}

internal object DailyLimitPolicy {
    private val busyStatusCodes = setOf(429, 503)

    /**
     * Cloudflare answers a WebSocket upgrade with HTTP 429/503 (or an "Error 1027" page) once the
     * Workers free-tier daily budget is used up. Retrying cannot succeed before the budget resets.
     */
    fun isDailyLimitResponse(
        statusCode: Int?,
        body: String?,
    ): Boolean = statusCode in busyStatusCodes || body?.contains("1027") == true

    /** Cloudflare resets the daily budget at 00:00 UTC. */
    fun nextResetEpochMs(nowEpochMs: Long): Long =
        Instant
            .ofEpochMilli(nowEpochMs)
            .atZone(ZoneOffset.UTC)
            .toLocalDate()
            .plusDays(1)
            .atStartOfDay(ZoneOffset.UTC)
            .toInstant()
            .toEpochMilli()

    fun isStillBusy(
        availability: ListenTogetherAvailability,
        nowEpochMs: Long,
    ): Boolean = availability is ListenTogetherAvailability.Busy && nowEpochMs < availability.retryAtEpochMs
}

fun ListenTogetherAvailability.Busy.message(context: Context): String =
    context.getString(
        R.string.listen_together_busy,
        DateFormat.getTimeFormat(context).format(Date(retryAtEpochMs)),
    )
