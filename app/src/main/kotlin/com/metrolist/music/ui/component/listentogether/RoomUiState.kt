/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.component.listentogether

import com.metrolist.music.listentogether.JoinRequestPayload
import com.metrolist.music.listentogether.ListenTogetherLinks
import com.metrolist.music.listentogether.OwnSuggestion
import com.metrolist.music.listentogether.RoomCodes
import com.metrolist.music.listentogether.RoomRole
import com.metrolist.music.listentogether.RoomState
import com.metrolist.music.listentogether.SuggestionReceivedPayload
import com.metrolist.music.listentogether.TrackInfo
import com.metrolist.music.listentogether.currentTrackOrNull
import com.metrolist.music.listentogether.queue
import com.metrolist.music.listentogether.users
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

// UI models: plain Kotlin copies of the protobuf objects, so composables get stable,
// comparable inputs and never hold generated Java classes.

data class TrackUi(
    val id: String,
    val title: String,
    val artist: String,
    val thumbnailUrl: String?,
    val durationMs: Long,
    val suggestedBy: String?,
)

enum class MemberStatus { LISTENING, LOADING, RECONNECTING }

data class MemberUi(
    val userId: String,
    val name: String,
    val isHost: Boolean,
    val isYou: Boolean,
    val status: MemberStatus,
)

data class JoinRequestUi(
    val userId: String,
    val name: String,
)

data class SuggestionUi(
    val id: String,
    val fromName: String,
    val track: TrackUi,
)

data class OwnSuggestionUi(
    val track: TrackUi,
    val outcome: OwnSuggestion.Outcome,
)

/** How the socket is doing while in a room, after the grace periods in [linkHealthAfter]. */
enum class LinkHealth { OK, RECONNECTING, RECONNECTING_LONG, LOST }

/** The single status line shown in the now-playing card and the player's room chip. */
sealed interface RoomStatus {
    data object InSync : RoomStatus

    data object Paused : RoomStatus

    data object NothingPlaying : RoomStatus

    data object LoadingForYou : RoomStatus

    /** [names] holds up to two names; [count] is everyone being waited for. */
    data class WaitingFor(
        val names: List<String>,
        val count: Int,
    ) : RoomStatus

    data object Reconnecting : RoomStatus

    data object Offline : RoomStatus

    data object Disconnected : RoomStatus

    data object HostOffline : RoomStatus

    data object TrackUnavailable : RoomStatus
}

/** Persistent problems that also get a banner at the top of the room screen. */
enum class RoomBanner { OFFLINE, RECONNECTING, DISCONNECTED }

data class RoomUi(
    val roomCode: String,
    val isHost: Boolean,
    val hostName: String,
    val members: List<MemberUi>,
    val nowPlaying: TrackUi?,
    val upNext: List<TrackUi>,
    val upNextRemaining: Int,
    val joinRequests: List<JoinRequestUi>,
    val suggestions: List<SuggestionUi>,
    val ownSuggestions: List<OwnSuggestionUi>,
    val status: RoomStatus,
    val banner: RoomBanner?,
) {
    val isAlone: Boolean get() = members.size <= 1
}

/** Everything the room UI is derived from, gathered from the client's flows. */
data class RoomInputs(
    val room: RoomState,
    val userId: String?,
    val role: RoomRole,
    val bufferingUserIds: List<String>,
    val joinRequests: List<JoinRequestPayload>,
    val suggestions: List<SuggestionReceivedPayload>,
    val ownSuggestions: List<OwnSuggestion>,
    val link: LinkHealth,
    val networkAvailable: Boolean,
    val localTrackUnavailable: Boolean,
)

const val UP_NEXT_PREVIEW_SIZE = 3

fun TrackInfo.toUi(): TrackUi =
    TrackUi(
        id = id,
        title = title,
        artist = artist,
        thumbnailUrl = thumbnail.takeIf(String::isNotBlank),
        durationMs = duration,
        suggestedBy = suggestedBy.takeIf(String::isNotBlank),
    )

fun reduceRoomUi(inputs: RoomInputs): RoomUi {
    val room = inputs.room
    val isHost = inputs.role == RoomRole.HOST
    val buffering = inputs.bufferingUserIds.toSet()
    val members =
        room.users
            .map { user ->
                MemberUi(
                    userId = user.userId,
                    name = user.username,
                    isHost = user.userId == room.hostId,
                    isYou = user.userId == inputs.userId,
                    status =
                        when {
                            !user.isConnected -> MemberStatus.RECONNECTING
                            user.userId in buffering -> MemberStatus.LOADING
                            else -> MemberStatus.LISTENING
                        },
                )
            }
            // Host first, the rest in the server's join order.
            .sortedByDescending { it.isHost }
    val host = members.firstOrNull { it.isHost }
    val currentTrack = room.currentTrackOrNull
    val upcoming = room.queue.filter { it.id != currentTrack?.id }

    return RoomUi(
        roomCode = room.roomCode,
        isHost = isHost,
        hostName = host?.name.orEmpty(),
        members = members,
        nowPlaying = currentTrack?.toUi(),
        upNext = upcoming.take(UP_NEXT_PREVIEW_SIZE).map(TrackInfo::toUi),
        upNextRemaining = (upcoming.size - UP_NEXT_PREVIEW_SIZE).coerceAtLeast(0),
        joinRequests = if (isHost) inputs.joinRequests.map { JoinRequestUi(it.userId, it.username) } else emptyList(),
        suggestions =
            if (isHost) {
                inputs.suggestions.map { SuggestionUi(it.suggestionId, it.fromUsername, it.trackInfo.toUi()) }
            } else {
                emptyList()
            },
        ownSuggestions = if (isHost) emptyList() else inputs.ownSuggestions.map { OwnSuggestionUi(it.track.toUi(), it.outcome) },
        status = roomStatus(inputs, members, host),
        banner =
            when {
                !inputs.networkAvailable -> RoomBanner.OFFLINE
                inputs.link == LinkHealth.LOST -> RoomBanner.DISCONNECTED
                inputs.link == LinkHealth.RECONNECTING_LONG -> RoomBanner.RECONNECTING
                else -> null
            },
    )
}

private fun roomStatus(
    inputs: RoomInputs,
    members: List<MemberUi>,
    host: MemberUi?,
): RoomStatus {
    val isGuest = inputs.role != RoomRole.HOST
    val waitingFor = members.filter { it.status == MemberStatus.LOADING && !it.isYou }
    val youAreLoading = members.any { it.isYou && it.status == MemberStatus.LOADING }
    return when {
        !inputs.networkAvailable -> RoomStatus.Offline
        inputs.link == LinkHealth.LOST -> RoomStatus.Disconnected
        inputs.link != LinkHealth.OK -> RoomStatus.Reconnecting
        isGuest && inputs.localTrackUnavailable -> RoomStatus.TrackUnavailable
        isGuest && host != null && host.status == MemberStatus.RECONNECTING -> RoomStatus.HostOffline
        waitingFor.isNotEmpty() -> RoomStatus.WaitingFor(waitingFor.take(2).map(MemberUi::name), waitingFor.size)
        youAreLoading -> RoomStatus.LoadingForYou
        inputs.room.currentTrackOrNull == null -> RoomStatus.NothingPlaying
        !inputs.room.isPlaying -> RoomStatus.Paused
        else -> RoomStatus.InSync
    }
}

/** Grace periods for a dropped socket, so brief blips never flash on screen. */
object LinkGrace {
    const val SILENT_MS = 3_000L
    const val BANNER_MS = 10_000L
}

/** What a dropped connection should look like [downForMs] after it dropped. */
fun linkHealthAfter(downForMs: Long): LinkHealth =
    when {
        downForMs < LinkGrace.SILENT_MS -> LinkHealth.OK
        downForMs < LinkGrace.BANNER_MS -> LinkHealth.RECONNECTING
        else -> LinkHealth.RECONNECTING_LONG
    }

/** A Busy retry time in the user's zone: [daysFromToday] is 1 when it falls on tomorrow. */
data class RetryTime(
    val epochMs: Long,
    val daysFromToday: Long,
)

fun retryTime(
    retryAtEpochMs: Long,
    nowEpochMs: Long,
    zone: ZoneId,
): RetryTime {
    val today = Instant.ofEpochMilli(nowEpochMs).atZone(zone).toLocalDate()
    val retryDay = Instant.ofEpochMilli(retryAtEpochMs).atZone(zone).toLocalDate()
    return RetryTime(retryAtEpochMs, ChronoUnit.DAYS.between(today, retryDay).coerceAtLeast(0))
}

object RoomCodeInput {
    /** Longest code any supported server issues. */
    val maxLength: Int = maxOf(RoomCodes.LENGTH, RoomCodes.LEGACY_LENGTH)

    /** Cleans typed or pasted text: invite links become their code, everything else is upper-cased alphanumerics. */
    fun sanitize(raw: String): String {
        ListenTogetherLinks.parseInviteCode(raw)?.let { return it }
        return raw
            .uppercase()
            .filter { it in 'A'..'Z' || it in '0'..'9' }
            .take(maxLength)
    }

    /** Pulls a room code out of clipboard text, if it holds an invite link or a bare code. */
    fun fromClipboard(text: String?): String? {
        val trimmed = text?.trim()?.takeIf { it.length <= 512 } ?: return null
        return ListenTogetherLinks.parseInviteCode(trimmed) ?: RoomCodes.normalize(trimmed)
    }

    /** Splits a code in two halves for reading aloud, e.g. "ABC-DEF"; the hyphen is not part of the code. */
    fun display(code: String): String = if (code.length < 6) code else "${code.take(code.length / 2)}-${code.drop(code.length / 2)}"

    /** Spells the code out so TalkBack reads it character by character. */
    fun spoken(code: String): String = code.toCharArray().joinToString(", ")
}
