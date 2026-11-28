/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.component.listentogether

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.metrolist.music.LocalNavController
import com.metrolist.music.LocalPlayerAwareWindowInsets
import com.metrolist.music.R
import com.metrolist.music.constants.ListenTogetherAutoApprovalKey
import com.metrolist.music.listentogether.ListenTogetherAvailability
import com.metrolist.music.listentogether.ListenTogetherEvent
import com.metrolist.music.listentogether.ListenTogetherManager
import com.metrolist.music.listentogether.ListenTogetherReasons
import com.metrolist.music.listentogether.RoomRequestFailure
import com.metrolist.music.listentogether.RoomRole
import com.metrolist.music.listentogether.users
import com.metrolist.music.ui.player.GuestControl
import com.metrolist.music.ui.player.GuestControlExplainer
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.get
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

val LocalListenTogetherFeedback = staticCompositionLocalOf<ListenTogetherFeedback?> { null }

@get:StringRes
internal val RoomRequestFailure.messageRes: Int
    get() =
        when (this) {
            RoomRequestFailure.ROOM_LIMIT -> R.string.lt_error_room_limit
            RoomRequestFailure.ROOM_FULL -> R.string.lt_error_room_full
            RoomRequestFailure.TOO_MANY_PENDING -> R.string.lt_error_too_many_pending
            RoomRequestFailure.INVALID_NAME -> R.string.lt_error_invalid_name
            RoomRequestFailure.SERVER_PROBLEM -> R.string.lt_error_server
        }

/** A one-off outcome the Start screen explains in a card until dismissed or a new attempt starts. */
sealed interface StartNotice {
    data class Removed(
        val hostName: String?,
    ) : StartNotice

    data class RoomEnded(
        val hostName: String?,
        val wasHost: Boolean,
    ) : StartNotice

    data class JoinDeclined(
        val roomNotFound: Boolean,
    ) : StartNotice

    data class ConnectionFailed(
        val message: String,
    ) : StartNotice

    /** The server turned the create or join down; the connection itself was fine. */
    data class RequestFailed(
        val failure: RoomRequestFailure,
    ) : StartNotice

    data object TimedOut : StartNotice
}

/**
 * The one place Listen Together talks to the user outside its own screen: maps client events to
 * localized snackbars (with actions), and keeps the outcomes the Start screen shows inline.
 * While the Listen Together screen is visible it renders those outcomes itself, so the
 * matching snackbars are skipped.
 */
@Stable
class ListenTogetherFeedback internal constructor(
    private val context: Context,
    private val manager: ListenTogetherManager,
    private val scope: CoroutineScope,
) {
    val snackbarHostState = SnackbarHostState()

    var startNotice by mutableStateOf<StartNotice?>(null)
        private set

    /** Set when the local user was promoted to host, until the room screen's card is dismissed. */
    var becameHost by mutableStateOf(false)
        private set

    private var visibleScreens = 0
    private val isScreenVisible: Boolean get() = visibleScreens > 0

    internal var openRoom: () -> Unit = {}
    internal var openSearch: () -> Unit = {}

    private val explainer = GuestControlExplainer()
    private var muteHintShown = false
    private var snackbarJob: Job? = null
    private var shownJoinRequestCount = 0

    // Kept from the last non-null room: events like KICKED arrive after the room is cleared.
    private var lastHostName: String? = null
    private var lastWasHost = false

    private val hostName: String?
        get() =
            manager.roomState.value
                ?.let { room -> room.users.firstOrNull { it.userId == room.hostId }?.username }
                ?.takeIf(String::isNotBlank)
                ?: lastHostName

    fun onScreenShown() {
        visibleScreens++
    }

    fun onScreenHidden() {
        visibleScreens--
    }

    fun clearStartNotice() {
        startNotice = null
    }

    fun showStartNotice(notice: StartNotice) {
        startNotice = notice
    }

    fun dismissBecameHost() {
        becameHost = false
    }

    fun announce(message: String) = show(message)

    /** Explains once per room why a guest's play button mutes instead of pausing. */
    fun hintGuestMute() {
        if (muteHintShown) return
        muteHintShown = true
        show(
            hostName?.let { context.getString(R.string.lt_guest_mute_hint, it) }
                ?: context.getString(R.string.lt_guest_mute_hint_no_name),
        )
    }

    /** Answers a tap on a control the host owns; returns how it was answered. */
    fun explainGuestControl(control: GuestControl): GuestControlExplainer.Response {
        val response = explainer.onBlockedTap(control, System.currentTimeMillis())
        if (!response.showExplanation) return response
        val host = hostName
        val message =
            when (control) {
                GuestControl.SKIP ->
                    host?.let { context.getString(R.string.lt_only_host_can_skip, it) }
                        ?: context.getString(R.string.lt_only_the_host_can_skip)
                GuestControl.SEEK ->
                    host?.let { context.getString(R.string.lt_only_host_can_seek, it) }
                        ?: context.getString(R.string.lt_only_the_host_can_seek)
                GuestControl.SHUFFLE_REPEAT ->
                    host?.let { context.getString(R.string.lt_only_host_can_shuffle, it) }
                        ?: context.getString(R.string.lt_only_the_host_can_shuffle)
            }
        val suggestAction = if (control == GuestControl.SKIP) openSearch else null
        show(message, actionLabel = suggestAction?.let { context.getString(R.string.lt_suggest_a_song) }, onAction = suggestAction)
        return response
    }

    internal suspend fun observeRoom() {
        manager.roomState.collect { room ->
            if (room == null) {
                explainer.reset()
                muteHintShown = false
                becameHost = false
                return@collect
            }
            lastHostName = room.users.firstOrNull { it.userId == room.hostId }?.username?.takeIf(String::isNotBlank)
            lastWasHost = manager.role.value == RoomRole.HOST
        }
    }

    internal suspend fun observeEvents() {
        manager.events.collect(::onEvent)
    }

    private fun onEvent(event: ListenTogetherEvent) {
        when (event) {
            is ListenTogetherEvent.RoomCreated -> startNotice = null

            is ListenTogetherEvent.JoinApproved -> {
                startNotice = null
                if (!isScreenVisible) {
                    val host = hostName
                    show(
                        host?.let { context.getString(R.string.lt_joined_room_of, it) } ?: context.getString(R.string.lt_joined_room),
                        actionLabel = context.getString(R.string.lt_view),
                        onAction = openRoom,
                    )
                }
            }

            is ListenTogetherEvent.JoinRejected -> {
                startNotice = StartNotice.JoinDeclined(event.roomNotFound)
                if (!isScreenVisible) show(context.getString(declinedMessage(event.roomNotFound)))
            }

            is ListenTogetherEvent.JoinRequestReceived -> {
                if (manager.role.value != RoomRole.HOST || isScreenVisible) return
                // Auto-approved requests turn into a "joined" snackbar instead.
                if (context.dataStore.get(ListenTogetherAutoApprovalKey, false)) return
                val pending = manager.pendingJoinRequests.value
                // Rapid requests are coalesced into one "N people" snackbar that opens the room.
                if (pending.size > 1 && shownJoinRequestCount > 0) {
                    show(
                        context.resources.getQuantityString(R.plurals.lt_people_want_to_join, pending.size, pending.size),
                        actionLabel = context.getString(R.string.lt_review),
                        onAction = openRoom,
                        onDismiss = { shownJoinRequestCount = 0 },
                    )
                } else if (pending.any { it.userId == event.userId }) {
                    show(
                        context.getString(R.string.lt_wants_to_join, event.username),
                        actionLabel = context.getString(R.string.lt_let_in),
                        onAction = { manager.approveJoin(event.userId) },
                        onDismiss = { shownJoinRequestCount = 0 },
                    )
                } else {
                    return
                }
                shownJoinRequestCount = pending.size
            }

            is ListenTogetherEvent.UserJoined -> {
                if (manager.role.value == RoomRole.HOST && !isScreenVisible) {
                    show(context.getString(R.string.lt_user_joined, event.username))
                }
            }

            is ListenTogetherEvent.HostChanged -> {
                if (event.newHostId == manager.userId.value) {
                    becameHost = true
                    if (!isScreenVisible) show(context.getString(R.string.lt_you_are_host_now), context.getString(R.string.lt_view), openRoom)
                } else {
                    show(context.getString(R.string.lt_new_host, event.newHostName))
                }
            }

            is ListenTogetherEvent.Kicked -> {
                val notice =
                    if (event.reason == ListenTogetherReasons.ROOM_CLOSED) {
                        StartNotice.RoomEnded(lastHostName, lastWasHost)
                    } else {
                        StartNotice.Removed(lastHostName)
                    }
                startNotice = notice
                if (!isScreenVisible) show(startNoticeText(notice))
            }

            is ListenTogetherEvent.ConnectionError -> {
                // The daily limit is shown from the availability flow, with its retry time.
                if (manager.availability.value is ListenTogetherAvailability.Busy) {
                    if (!isScreenVisible) show(event.error)
                    return
                }
                if (manager.roomState.value == null) startNotice = StartNotice.ConnectionFailed(event.error)
                if (!isScreenVisible) show(event.error)
            }

            is ListenTogetherEvent.ServerError -> {
                val failure = event.failure
                if (failure != null) {
                    val notice = StartNotice.RequestFailed(failure)
                    startNotice = notice
                    if (!isScreenVisible) show(startNoticeText(notice))
                } else {
                    onServerError(event.code)
                }
            }

            is ListenTogetherEvent.SuggestionSent ->
                show(hostName?.let { context.getString(R.string.lt_suggested_to, it) } ?: context.getString(R.string.lt_suggested_to_host))

            is ListenTogetherEvent.SuggestionApproved ->
                show(
                    hostName?.let { context.getString(R.string.lt_suggestion_added_by, it, event.title) }
                        ?: context.getString(R.string.lt_suggestion_added, event.title),
                )

            is ListenTogetherEvent.SuggestionRejected -> {
                val host = hostName
                show(
                    when {
                        event.title != null && host != null -> context.getString(R.string.lt_suggestion_not_added_by, host, event.title)
                        event.title != null -> context.getString(R.string.lt_suggestion_not_added, event.title)
                        else -> context.getString(R.string.lt_a_suggestion_not_added)
                    },
                )
            }

            else -> Unit
        }
    }

    private fun onServerError(code: String) {
        when (code) {
            "rate_limited" -> show(context.getString(R.string.listen_together_rate_limited))
            "duplicate_suggestion" -> show(context.getString(R.string.lt_already_suggested))
            "too_many_suggestions", "suggestions_full" -> show(context.getString(R.string.lt_too_many_suggestions))
            "queue_full" -> show(context.getString(R.string.lt_queue_full))
            "not_host" -> show(context.getString(R.string.lt_error_not_host))
            "session_not_found", "room_not_found" -> {
                // A guest rejoins on its own after session_not_found; only a room that is gone matters.
                if (manager.roomState.value != null || manager.roomRequest.value != null) return
                if (code == "room_not_found" && startNotice is StartNotice.JoinDeclined) return
                val notice = StartNotice.RoomEnded(lastHostName, lastWasHost)
                startNotice = notice
                if (!isScreenVisible) show(startNoticeText(notice))
            }
        }
    }

    fun startNoticeText(notice: StartNotice): String =
        when (notice) {
            is StartNotice.Removed ->
                notice.hostName?.let { context.getString(R.string.lt_removed_by, it) } ?: context.getString(R.string.lt_removed)
            is StartNotice.RoomEnded ->
                when {
                    notice.wasHost -> context.getString(R.string.lt_your_room_ended)
                    notice.hostName != null -> context.getString(R.string.lt_room_ended_by, notice.hostName)
                    else -> context.getString(R.string.lt_room_ended)
                }
            is StartNotice.JoinDeclined -> context.getString(declinedMessage(notice.roomNotFound))
            is StartNotice.ConnectionFailed -> notice.message
            is StartNotice.RequestFailed -> context.getString(notice.failure.messageRes)
            StartNotice.TimedOut -> context.getString(R.string.lt_timed_out)
        }

    private fun declinedMessage(roomNotFound: Boolean): Int = if (roomNotFound) R.string.lt_code_not_found else R.string.lt_join_declined

    private fun show(
        message: String,
        actionLabel: String? = null,
        onAction: (() -> Unit)? = null,
        onDismiss: () -> Unit = {},
    ) {
        // A newer message replaces the one on screen instead of queueing behind it.
        snackbarJob?.cancel()
        snackbarJob =
            scope.launch {
                val result =
                    snackbarHostState.showSnackbar(
                        message = message,
                        actionLabel = actionLabel,
                        withDismissAction = actionLabel != null,
                        duration = if (actionLabel != null) SnackbarDuration.Long else SnackbarDuration.Short,
                    )
                if (result == SnackbarResult.ActionPerformed) onAction?.invoke()
                onDismiss()
            }
    }
}

@Composable
fun rememberListenTogetherFeedback(manager: ListenTogetherManager): ListenTogetherFeedback {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    return remember(manager) { ListenTogetherFeedback(context, manager, scope) }
}

/**
 * Renders Listen Together snackbars above the player and app content, and keeps the feedback
 * controller fed with client events. Place it once, at the bottom of the app's root box.
 */
@Composable
fun ListenTogetherFeedbackHost(
    feedback: ListenTogetherFeedback,
    modifier: Modifier = Modifier,
) {
    val navController = LocalNavController.current
    val openListenTogether = rememberOpenListenTogether()
    val openRoom by rememberUpdatedState(openListenTogether)
    LaunchedEffect(feedback, navController) {
        feedback.openRoom = { openRoom() }
        feedback.openSearch = { navController.navigate("search_input") { launchSingleTop = true } }
        launch { feedback.observeRoom() }
        feedback.observeEvents()
    }
    SnackbarHost(
        hostState = feedback.snackbarHostState,
        modifier =
            modifier.windowInsetsPadding(
                LocalPlayerAwareWindowInsets.current.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal),
            ),
    )
}
