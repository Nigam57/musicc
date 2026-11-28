/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.listentogether

import androidx.media3.common.Player
import kotlin.math.abs
import kotlin.math.max

internal const val SOFT_SYNC_THRESHOLD_MS = 50L
internal const val HARD_SYNC_THRESHOLD_MS = 750L
internal const val DRIFT_CORRECTION_SPEED = 0.02f

/** While playing, the host re-sends its position at most this often when nothing else changed. */
internal const val ANCHOR_REFRESH_INTERVAL_MS = 120_000L

/** After the quick pings that follow every (re)connect, the clock offset is re-measured this often. */
internal const val CLOCK_SYNC_INTERVAL_MS = 15 * 60 * 1000L

/** How long a drift check waits for the first clock sample before giving up on that anchor. */
internal const val CLOCK_SYNC_WAIT_MS = 5_000L

/**
 * Hard seeks one catch-up may make. A seek rebuffers, which itself leaves the guest behind, so
 * the result is checked again once the player is ready.
 */
internal const val MAX_CATCH_UP_HARD_SEEKS = 2

internal sealed interface DriftCorrection {
    data object None : DriftCorrection

    /** Nudge playback speed by [speedMultiplier] until the drift falls back under the soft threshold. */
    data class Soft(
        val speedMultiplier: Float,
    ) : DriftCorrection

    data object Hard : DriftCorrection
}

/** [driftMs] is the anchor-derived target position minus the local position (positive: guest is behind). */
internal fun driftCorrectionFor(driftMs: Long): DriftCorrection {
    val absoluteDrift = abs(driftMs)
    return when {
        absoluteDrift <= SOFT_SYNC_THRESHOLD_MS -> DriftCorrection.None
        absoluteDrift >= HARD_SYNC_THRESHOLD_MS -> DriftCorrection.Hard
        driftMs > 0L -> DriftCorrection.Soft(1f + DRIFT_CORRECTION_SPEED)
        else -> DriftCorrection.Soft(1f - DRIFT_CORRECTION_SPEED)
    }
}

/** The host's position at [serverNow] for an anchor taken while playing, or null until the clock is synced. */
internal fun anchorTargetPosition(
    anchorPosition: Long,
    anchorServerTime: Long?,
    serverNow: Long?,
): Long? {
    if (serverNow == null || anchorServerTime == null || anchorServerTime <= 0L) return null
    return anchorPosition + max(0L, serverNow - anchorServerTime)
}

/**
 * The correction a playing guest needs to reach the host's timeline, or null while it cannot be
 * judged yet: the player is still loading or seeking (its position does not advance), or the
 * clock offset is unknown.
 */
internal fun catchUpCorrection(
    anchorPosition: Long,
    anchorServerTime: Long?,
    serverNow: Long?,
    localPosition: Long,
    playerReady: Boolean,
): DriftCorrection? {
    if (!playerReady) return null
    val target = anchorTargetPosition(anchorPosition, anchorServerTime, serverNow) ?: return null
    return driftCorrectionFor(target - localPosition)
}

internal fun isClockSyncDue(
    nowMs: Long,
    lastPingAtMs: Long,
): Boolean = nowMs - lastPingAtMs >= CLOCK_SYNC_INTERVAL_MS

/**
 * Whether a returning network should replace a pending reconnect (or a given-up one) with an
 * immediate attempt. Open or opening sockets are left alone.
 */
internal fun shouldReconnectOnNetworkAvailable(
    connectionState: ConnectionState,
    hasSessionToResume: Boolean,
    isBusy: Boolean,
): Boolean =
    hasSessionToResume &&
        !isBusy &&
        (
            connectionState == ConnectionState.RECONNECTING ||
                connectionState == ConnectionState.DISCONNECTED ||
                connectionState == ConnectionState.ERROR
        )

/**
 * Remembers the upcoming queue the host last sent (in a CHANGE_TRACK or SYNC_QUEUE), so a
 * SYNC_QUEUE is only sent when the queue really differs. Every incoming message costs server budget.
 */
internal class SentQueueTracker {
    private data class SentQueue(
        val title: String?,
        val tracks: List<TrackInfo>,
    )

    private var lastSent: SentQueue? = null

    fun differsFromLastSent(
        title: String?,
        tracks: List<TrackInfo>,
    ): Boolean = lastSent != SentQueue(title, tracks)

    fun markSent(
        title: String?,
        tracks: List<TrackInfo>,
    ) {
        lastSent = SentQueue(title, tracks)
    }

    fun clear() {
        lastSent = null
    }
}

internal fun shouldRefreshAnchor(
    nowMs: Long,
    lastAnchorSentAtMs: Long,
    isPlaying: Boolean,
): Boolean = isPlaying && nowMs - lastAnchorSentAtMs >= ANCHOR_REFRESH_INTERVAL_MS

internal enum class HostTransition {
    GAINED,
    LOST,
    UNCHANGED,
}

/**
 * Decides what a HOST_CHANGED means for the local user. [previousRole] must be the role the
 * manager last acted on, not the client's role flow, which has already been updated by the time
 * the event is handled.
 */
internal fun hostTransition(
    previousRole: RoomRole,
    newHostId: String,
    localUserId: String?,
): HostTransition {
    val wasHost = previousRole == RoomRole.HOST
    val isHost = localUserId != null && newHostId == localUserId
    return when {
        isHost && !wasHost -> HostTransition.GAINED
        !isHost && wasHost -> HostTransition.LOST
        else -> HostTransition.UNCHANGED
    }
}

private val guestBlockedPlayerCommands =
    setOf(
        Player.COMMAND_PLAY_PAUSE,
        Player.COMMAND_STOP,
        Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
        Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
        Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
        Player.COMMAND_SEEK_TO_PREVIOUS,
        Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
        Player.COMMAND_SEEK_TO_NEXT,
        Player.COMMAND_SEEK_TO_MEDIA_ITEM,
        Player.COMMAND_SEEK_BACK,
        Player.COMMAND_SEEK_FORWARD,
        Player.COMMAND_SET_SPEED_AND_PITCH,
        Player.COMMAND_SET_SHUFFLE_MODE,
        Player.COMMAND_SET_REPEAT_MODE,
        Player.COMMAND_SET_MEDIA_ITEM,
        Player.COMMAND_CHANGE_MEDIA_ITEMS,
    )

/**
 * Player commands a Listen Together guest may not issue through the media session (notification,
 * lock screen, Bluetooth, Android Auto). Volume commands stay allowed because volume is local.
 */
internal fun isGuestBlockedPlayerCommand(command: Int): Boolean = command in guestBlockedPlayerCommands
