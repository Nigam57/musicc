/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.metrolist.music.LocalListenTogetherManager
import com.metrolist.music.R
import com.metrolist.music.listentogether.RoomRole
import com.metrolist.music.listentogether.users
import com.metrolist.music.ui.component.listentogether.LocalListenTogetherFeedback

/** Player controls a Listen Together guest cannot use; tapping one explains why instead of acting. */
enum class GuestControl { SKIP, SEEK, SHUFFLE_REPEAT }

/** M3 disabled-content emphasis, used for controls the host owns. */
const val GUEST_BLOCKED_ALPHA = 0.38f

/**
 * Decides how a tap on a blocked control is answered: the first tap per control explains with a
 * snackbar, later taps only buzz, and the snackbar comes back at most every [repeatIntervalMs].
 */
class GuestControlExplainer(
    private val repeatIntervalMs: Long = 10_000L,
) {
    data class Response(
        val showExplanation: Boolean,
        val haptic: Boolean,
    )

    private val lastExplainedAt = mutableMapOf<GuestControl, Long>()

    fun onBlockedTap(
        control: GuestControl,
        nowMs: Long,
    ): Response {
        val last = lastExplainedAt[control]
        val explain = last == null || nowMs - last >= repeatIntervalMs
        if (explain) lastExplainedAt[control] = nowMs
        return Response(showExplanation = explain, haptic = last != null)
    }

    fun reset() = lastExplainedAt.clear()
}

/**
 * The local user's Listen Together role, observed from the client so every player surface
 * updates on join, leave, kick and host changes.
 */
@Composable
fun rememberListenTogetherRole(): RoomRole {
    val manager = LocalListenTogetherManager.current ?: return RoomRole.NONE
    val role by manager.role.collectAsStateWithLifecycle()
    return role
}

@Composable
fun rememberIsListenTogetherGuest(): Boolean = rememberListenTogetherRole() == RoomRole.GUEST

/** The current room host's display name, or null outside a room. */
@Composable
fun rememberRoomHostName(): String? {
    val manager = LocalListenTogetherManager.current ?: return null
    val room by manager.roomState.collectAsStateWithLifecycle()
    return remember(room) {
        room?.let { state -> state.users.firstOrNull { it.userId == state.hostId }?.username?.takeIf(String::isNotBlank) }
    }
}

/** Returns the click handler for a control the host owns: it explains and gives haptic feedback. */
@Composable
fun rememberGuestControlGate(): (GuestControl) -> Unit {
    val feedback = LocalListenTogetherFeedback.current
    val haptic = LocalHapticFeedback.current
    return remember(feedback, haptic) {
        { control ->
            val response = feedback?.explainGuestControl(control)
            if (response?.haptic == true) haptic.performHapticFeedback(HapticFeedbackType.Reject)
        }
    }
}

/** The TalkBack state for a control the host owns, so it never reads as simply broken. */
@Composable
fun guestBlockedDescription(hostName: String?): String =
    if (hostName.isNullOrBlank()) {
        stringResource(R.string.lt_controlled_by_host)
    } else {
        stringResource(R.string.lt_controlled_by, hostName)
    }

/** Adds [description] (see [guestBlockedDescription]) as the control's state; null leaves it untouched. */
fun Modifier.guestBlocked(description: String?): Modifier =
    if (description == null) this else semantics { stateDescription = description }
