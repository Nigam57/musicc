/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.component.listentogether

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.metrolist.music.LocalPlayerConnection
import com.metrolist.music.listentogether.ConnectionState
import com.metrolist.music.listentogether.JoinRequestPayload
import com.metrolist.music.listentogether.ListenTogetherManager
import com.metrolist.music.listentogether.OwnSuggestion
import com.metrolist.music.listentogether.RoomRole
import com.metrolist.music.listentogether.RoomState
import com.metrolist.music.listentogether.SuggestionReceivedPayload
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest

/** Buffering shorter than this is not worth announcing; it happens on nearly every track change. */
private const val BUFFERING_REVEAL_DELAY_MS = 700L

private enum class LinkBucket { UP, DOWN, LOST }

/** Applies the [LinkGrace] periods to the raw connection state of a room. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun linkHealthFlow(
    connectionState: Flow<ConnectionState>,
    inRoom: Flow<Boolean>,
): Flow<LinkHealth> =
    combine(connectionState, inRoom) { state, isInRoom ->
        when {
            !isInRoom || state == ConnectionState.CONNECTED -> LinkBucket.UP
            state == ConnectionState.ERROR -> LinkBucket.LOST
            // CONNECTING/RECONNECTING/DISCONNECTED alternate while retrying; they are one outage.
            else -> LinkBucket.DOWN
        }
    }.distinctUntilChanged()
        .transformLatest { bucket ->
            when (bucket) {
                LinkBucket.UP -> emit(LinkHealth.OK)
                LinkBucket.LOST -> emit(LinkHealth.LOST)
                LinkBucket.DOWN -> {
                    emit(linkHealthAfter(0L))
                    delay(LinkGrace.SILENT_MS)
                    emit(linkHealthAfter(LinkGrace.SILENT_MS))
                    delay(LinkGrace.BANNER_MS - LinkGrace.SILENT_MS)
                    emit(linkHealthAfter(LinkGrace.BANNER_MS))
                }
            }
        }.distinctUntilChanged()

/** Holds back a non-empty list for [delayMs]; once shown, later changes pass straight through. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun Flow<List<String>>.revealAfter(delayMs: Long): Flow<List<String>> =
    flow {
        var showing = false
        emitAll(
            transformLatest { list ->
                if (list.isEmpty()) {
                    showing = false
                    emit(list)
                } else {
                    if (!showing) delay(delayMs)
                    showing = true
                    emit(list)
                }
            },
        )
    }

private data class RoomCore(
    val room: RoomState?,
    val userId: String?,
    val role: RoomRole,
)

private data class RoomInbox(
    val joinRequests: List<JoinRequestPayload>,
    val suggestions: List<SuggestionReceivedPayload>,
    val ownSuggestions: List<OwnSuggestion>,
)

private data class RoomHealth(
    val link: LinkHealth,
    val networkAvailable: Boolean,
    val bufferingUserIds: List<String>,
    val localTrackUnavailable: Boolean,
)

/** The room as the UI shows it, or null outside a room. Emits only when something visible changed. */
fun roomUiFlow(
    manager: ListenTogetherManager,
    localPlaybackFailed: Flow<Boolean>,
): Flow<RoomUi?> {
    val core = combine(manager.roomState, manager.userId, manager.role) { room, userId, role -> RoomCore(room, userId, role) }
    val inbox =
        combine(manager.pendingJoinRequests, manager.pendingSuggestions, manager.ownSuggestions) { requests, suggestions, own ->
            RoomInbox(requests, suggestions, own)
        }
    val health =
        combine(
            linkHealthFlow(manager.connectionState, manager.roomState.map { it != null }),
            manager.networkAvailable,
            manager.bufferingUsers.revealAfter(BUFFERING_REVEAL_DELAY_MS),
            localPlaybackFailed,
        ) { link, online, buffering, failed -> RoomHealth(link, online, buffering, failed) }
    return combine(core, inbox, health) { c, i, h ->
        val room = c.room ?: return@combine null
        reduceRoomUi(
            RoomInputs(
                room = room,
                userId = c.userId,
                role = c.role,
                bufferingUserIds = h.bufferingUserIds,
                joinRequests = i.joinRequests,
                suggestions = i.suggestions,
                ownSuggestions = i.ownSuggestions,
                link = h.link,
                networkAvailable = h.networkAvailable,
                localTrackUnavailable = h.localTrackUnavailable,
            ),
        )
    }.distinctUntilChanged()
}

/** Synchronous first value, so a screen opened while in a room never flashes the Start screen. */
private fun currentRoomUi(manager: ListenTogetherManager): RoomUi? {
    val room = manager.roomState.value ?: return null
    return reduceRoomUi(
        RoomInputs(
            room = room,
            userId = manager.userId.value,
            role = manager.role.value,
            bufferingUserIds = emptyList(),
            joinRequests = manager.pendingJoinRequests.value,
            suggestions = manager.pendingSuggestions.value,
            ownSuggestions = manager.ownSuggestions.value,
            link = LinkHealth.OK,
            networkAvailable = manager.networkAvailable.value,
            localTrackUnavailable = false,
        ),
    )
}

@Composable
fun rememberRoomUi(manager: ListenTogetherManager): State<RoomUi?> {
    val playerConnection = LocalPlayerConnection.current
    val flow =
        remember(manager, playerConnection) {
            roomUiFlow(manager, playerConnection?.error?.map { it != null } ?: flowOf(false))
        }
    return flow.collectAsStateWithLifecycle(initialValue = remember(manager) { currentRoomUi(manager) })
}

/** The slice of the room the player's room chip shows. */
data class RoomChipUi(
    val isHost: Boolean,
    val hostName: String,
    val memberCount: Int,
    val avatarNames: List<String>,
    val status: RoomStatus,
    val pendingRequests: Int,
)

@Composable
fun rememberRoomChipUi(manager: ListenTogetherManager): State<RoomChipUi?> {
    val playerConnection = LocalPlayerConnection.current
    val flow =
        remember(manager, playerConnection) {
            roomUiFlow(manager, playerConnection?.error?.map { it != null } ?: flowOf(false))
                .map { room -> room?.toChipUi() }
                .distinctUntilChanged()
        }
    return flow.collectAsStateWithLifecycle(initialValue = remember(manager) { currentRoomUi(manager)?.toChipUi() })
}

private fun RoomUi.toChipUi(): RoomChipUi =
    RoomChipUi(
        isHost = isHost,
        hostName = hostName,
        memberCount = members.size,
        avatarNames = members.take(3).map(MemberUi::name),
        status = status,
        pendingRequests = joinRequests.size,
    )
