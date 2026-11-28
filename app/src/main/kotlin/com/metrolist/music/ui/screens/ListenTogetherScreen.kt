/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.screens

import android.content.ClipboardManager
import android.content.ClipDescription
import android.text.format.DateFormat
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.metrolist.music.LocalListenTogetherManager
import com.metrolist.music.LocalPlayerAwareWindowInsets
import com.metrolist.music.LocalPlayerConnection
import com.metrolist.music.R
import com.metrolist.music.constants.AccountNameKey
import com.metrolist.music.constants.ListenTogetherInTopBarKey
import com.metrolist.music.constants.ListenTogetherUsernameKey
import com.metrolist.music.listentogether.ListenTogetherAvailability
import com.metrolist.music.listentogether.ListenTogetherManager
import com.metrolist.music.listentogether.RoomCodes
import com.metrolist.music.listentogether.RoomRequest
import com.metrolist.music.ui.component.IconButton as LongPressIconButton
import com.metrolist.music.ui.component.listentogether.AloneCard
import com.metrolist.music.ui.component.listentogether.BecameHostCard
import com.metrolist.music.ui.component.listentogether.BlockMemberDialog
import com.metrolist.music.ui.component.listentogether.DisplayNameSheet
import com.metrolist.music.ui.component.listentogether.GuestActionsRow
import com.metrolist.music.ui.component.listentogether.GuestVolumeSheet
import com.metrolist.music.ui.component.listentogether.InviteSheet
import com.metrolist.music.ui.component.listentogether.LeaveRoomDialog
import com.metrolist.music.ui.component.listentogether.ListenTogetherFeedback
import com.metrolist.music.ui.component.listentogether.LocalListenTogetherFeedback
import com.metrolist.music.ui.component.listentogether.MAX_DISPLAY_NAME_LENGTH
import com.metrolist.music.ui.component.listentogether.MakeHostDialog
import com.metrolist.music.ui.component.listentogether.MembersSection
import com.metrolist.music.ui.component.listentogether.MembersSheet
import com.metrolist.music.ui.component.listentogether.NeedsYouCard
import com.metrolist.music.ui.component.listentogether.NoticeCard
import com.metrolist.music.ui.component.listentogether.RoomBannerCard
import com.metrolist.music.ui.component.listentogether.RoomCard
import com.metrolist.music.ui.component.listentogether.RoomCodeField
import com.metrolist.music.ui.component.listentogether.RoomCodeInput
import com.metrolist.music.ui.component.listentogether.RoomNowPlayingCard
import com.metrolist.music.ui.component.listentogether.RoomUi
import com.metrolist.music.ui.component.listentogether.SectionHeader
import com.metrolist.music.ui.component.listentogether.StartNotice
import com.metrolist.music.ui.component.listentogether.TrackArtwork
import com.metrolist.music.ui.component.listentogether.UpNextSection
import com.metrolist.music.ui.component.listentogether.YourSuggestionsSection
import com.metrolist.music.ui.component.listentogether.rememberPlaybackProgress
import com.metrolist.music.ui.component.listentogether.rememberRoomUi
import com.metrolist.music.ui.component.listentogether.retryTime
import com.metrolist.music.ui.utils.backToMain
import com.metrolist.music.utils.joinToArtistString
import com.metrolist.music.utils.rememberPreference
import kotlinx.coroutines.delay
import java.time.ZoneId
import java.util.Date

/** A create/join that becomes no room within this time is cancelled with a retry offer. */
private const val ROOM_REQUEST_TIMEOUT_MS = 12_000L

private const val LISTEN_TOGETHER_SETTINGS_ROUTE = "settings/integrations/listen_together"

private enum class StartAction { CREATE, JOIN }

/**
 * The Listen Together destination: the Start screen outside a room, the Room screen inside one.
 * There is no connect step; starting or joining opens the connection.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ListenTogetherScreen(
    navController: NavController,
    showTopBar: Boolean = false,
) {
    val manager = LocalListenTogetherManager.current
    if (manager == null) {
        NotConfiguredContent()
        return
    }
    val feedback = LocalListenTogetherFeedback.current
    DisposableEffect(feedback) {
        feedback?.onScreenShown()
        onDispose { feedback?.onScreenHidden() }
    }

    val roomUi by rememberRoomUi(manager)
    val (inTopBarPreference) = rememberPreference(ListenTogetherInTopBarKey, defaultValue = true)
    val useOwnTopBar = showTopBar || inTopBarPreference
    val insets = LocalPlayerAwareWindowInsets.current.asPaddingValues()
    val contentPadding =
        PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = insets.calculateTopPadding() + 8.dp,
            bottom = insets.calculateBottomPadding() + 16.dp,
        )
    val openSettings = { navController.navigate(LISTEN_TOGETHER_SETTINGS_ROUTE) }
    val openSearch = { navController.navigate("search_input") { launchSingleTop = true } }

    var showInvite by rememberSaveable { mutableStateOf(false) }
    var showLeave by rememberSaveable { mutableStateOf(false) }

    AnimatedContent(
        targetState = roomUi,
        contentKey = { it != null },
        transitionSpec = { fadeIn(tween(300)) togetherWith fadeOut(tween(300)) },
        label = "listenTogetherDestination",
        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
    ) { room ->
        if (room == null) {
            StartContent(
                manager = manager,
                feedback = feedback,
                contentPadding = contentPadding,
                header = {
                    if (!useOwnTopBar) {
                        InlineHeader(title = null) { StartActions(onOpenSettings = openSettings) }
                    }
                },
            )
        } else {
            RoomContent(
                room = room,
                manager = manager,
                feedback = feedback,
                contentPadding = contentPadding,
                onOpenSearch = openSearch,
                onInvite = { showInvite = true },
                header = {
                    if (!useOwnTopBar) {
                        InlineHeader(title = roomTitle(room)) {
                            RoomActions(
                                room = room,
                                onInvite = { showInvite = true },
                                onResync = manager::requestSync,
                                onOpenSettings = openSettings,
                                onLeave = { showLeave = true },
                            )
                        }
                    }
                },
            )
        }
    }

    val room = roomUi
    if (room != null && showInvite) {
        InviteSheet(roomCode = room.roomCode, title = inviteTitle(room), onDismiss = { showInvite = false })
    }
    if (room != null && showLeave) {
        LeaveRoomDialog(
            room = room,
            onDismiss = { showLeave = false },
            onLeave = {
                showLeave = false
                manager.leaveRoom()
            },
            onHandOverAndLeave = { member ->
                showLeave = false
                manager.transferHostAndLeave(member.userId)
            },
        )
    }

    if (useOwnTopBar) {
        TopAppBar(
            title = {
                Text(
                    text = room?.let { roomTitle(it) } ?: stringResource(R.string.listen_together),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            navigationIcon = {
                LongPressIconButton(onClick = navController::navigateUp, onLongClick = navController::backToMain) {
                    Icon(painterResource(R.drawable.arrow_back), contentDescription = stringResource(R.string.lt_back))
                }
            },
            actions = {
                if (room == null) {
                    StartActions(onOpenSettings = openSettings)
                } else {
                    RoomActions(
                        room = room,
                        onInvite = { showInvite = true },
                        onResync = manager::requestSync,
                        onOpenSettings = openSettings,
                        onLeave = { showLeave = true },
                    )
                }
            },
        )
    }
}

@Composable
private fun roomTitle(room: RoomUi): String =
    if (room.isHost || room.hostName.isBlank()) stringResource(R.string.lt_your_room) else stringResource(R.string.lt_room_of, room.hostName)

@Composable
private fun inviteTitle(room: RoomUi): String =
    if (room.isHost || room.hostName.isBlank()) stringResource(R.string.lt_invite_to_your_room) else stringResource(R.string.lt_invite_to_room_of, room.hostName)

@Composable
private fun InlineHeader(
    title: String?,
    actions: @Composable () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(
            text = title.orEmpty(),
            style = MaterialTheme.typography.titleLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        actions()
    }
}

@Composable
private fun StartActions(onOpenSettings: () -> Unit) {
    IconButton(onClick = onOpenSettings) {
        Icon(painterResource(R.drawable.settings), contentDescription = stringResource(R.string.lt_settings))
    }
}

@Composable
private fun RoomActions(
    room: RoomUi,
    onInvite: () -> Unit,
    onResync: () -> Unit,
    onOpenSettings: () -> Unit,
    onLeave: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    IconButton(onClick = onInvite) {
        Icon(painterResource(R.drawable.share), contentDescription = stringResource(R.string.lt_invite))
    }
    Box {
        IconButton(onClick = { menuOpen = true }) {
            Icon(painterResource(R.drawable.more_vert), contentDescription = stringResource(R.string.more_options))
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            if (!room.isHost) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.resync)) },
                    leadingIcon = { Icon(painterResource(R.drawable.replay), contentDescription = null) },
                    onClick = {
                        menuOpen = false
                        onResync()
                    },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(if (room.isHost) R.string.lt_room_settings else R.string.lt_settings)) },
                leadingIcon = { Icon(painterResource(R.drawable.settings), contentDescription = null) },
                onClick = {
                    menuOpen = false
                    onOpenSettings()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.leave_room)) },
                leadingIcon = { Icon(painterResource(R.drawable.logout), contentDescription = null) },
                onClick = {
                    menuOpen = false
                    onLeave()
                },
            )
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Start screen
// ---------------------------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun StartContent(
    manager: ListenTogetherManager,
    feedback: ListenTogetherFeedback?,
    contentPadding: PaddingValues,
    header: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val playerConnection = LocalPlayerConnection.current
    val request by manager.roomRequest.collectAsStateWithLifecycle()
    val availability by manager.availability.collectAsStateWithLifecycle()
    val online by manager.networkAvailable.collectAsStateWithLifecycle()
    val mediaMetadata = playerConnection?.mediaMetadata?.collectAsStateWithLifecycle()?.value

    var savedName by rememberPreference(ListenTogetherUsernameKey, defaultValue = "")
    val accountName by rememberPreference(AccountNameKey, defaultValue = "")
    // Prefilled from the YouTube account only on this device; nothing is shared until a room is joined.
    val displayName = savedName.ifBlank { accountName }.trim().take(MAX_DISPLAY_NAME_LENGTH)

    var code by rememberSaveable { mutableStateOf("") }
    var actionAwaitingName by rememberSaveable { mutableStateOf<StartAction?>(null) }
    var showNameSheet by rememberSaveable { mutableStateOf(false) }

    // Busy turns back into Available on its own once the retry time has passed.
    val busyUntil by produceState<Long?>(initialValue = null, availability) {
        val busy = availability as? ListenTogetherAvailability.Busy
        val wait = busy?.let { it.retryAtEpochMs - System.currentTimeMillis() } ?: 0L
        if (busy == null || wait <= 0L) {
            value = null
            return@produceState
        }
        value = busy.retryAtEpochMs
        delay(wait)
        value = null
    }
    val busyRetryAt = busyUntil
    val blockedReason =
        when {
            !online -> stringResource(R.string.lt_start_offline)
            busyRetryAt != null -> {
                val retry = retryTime(busyRetryAt, System.currentTimeMillis(), ZoneId.systemDefault())
                val time = DateFormat.getTimeFormat(context).format(Date(retry.epochMs))
                if (retry.daysFromToday > 0) stringResource(R.string.lt_busy_until_tomorrow, time) else stringResource(R.string.lt_busy_until, time)
            }
            else -> null
        }

    val currentRequest = request
    LaunchedEffect(currentRequest) {
        val connecting = currentRequest == RoomRequest.Creating || (currentRequest is RoomRequest.Joining && !currentRequest.awaitingApproval)
        if (!connecting) return@LaunchedEffect
        delay(ROOM_REQUEST_TIMEOUT_MS)
        if (manager.roomRequest.value == currentRequest) {
            manager.leaveRoom()
            feedback?.showStartNotice(StartNotice.TimedOut)
        }
    }

    fun perform(
        action: StartAction,
        name: String,
    ) {
        savedName = name
        feedback?.clearStartNotice()
        when (action) {
            StartAction.CREATE -> manager.createRoom(name)
            StartAction.JOIN -> manager.joinRoom(code, name)
        }
    }

    fun start(action: StartAction) {
        if (displayName.isBlank()) {
            actionAwaitingName = action
            showNameSheet = true
        } else {
            perform(action, displayName)
        }
    }

    val notice = feedback?.startNotice
    val canAct = currentRequest == null && blockedReason == null

    Column(
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier =
            Modifier
                .fillMaxSize()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(contentPadding),
    ) {
        header()
        Text(
            text = stringResource(R.string.lt_start_intro),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (blockedReason != null) {
            NoticeCard(text = blockedReason, isError = false)
        }
        if (feedback != null && notice != null && notice !is StartNotice.JoinDeclined) {
            NoticeCard(
                text = feedback.startNoticeText(notice),
                isError = notice is StartNotice.ConnectionFailed || notice is StartNotice.TimedOut || notice is StartNotice.RequestFailed,
                onDismiss = feedback::clearStartNotice,
            )
        }

        StartRoomCard(
            trackTitle = mediaMetadata?.title,
            trackArtist = mediaMetadata?.artists?.joinToArtistString(", ") { it.name },
            thumbnailUrl = mediaMetadata?.thumbnailUrl,
            isStarting = currentRequest == RoomRequest.Creating,
            enabled = canAct,
            onStart = { start(StartAction.CREATE) },
        )

        JoinRoomCard(
            code = code,
            onCodeChange = {
                code = it
                if (notice is StartNotice.JoinDeclined) feedback?.clearStartNotice()
            },
            request = currentRequest,
            declined = notice as? StartNotice.JoinDeclined,
            declinedText = (notice as? StartNotice.JoinDeclined)?.let { feedback?.startNoticeText(it) },
            enabled = canAct,
            onJoin = { if (RoomCodes.isValid(code)) start(StartAction.JOIN) },
            onCancel = manager::leaveRoom,
        )

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.lt_you_will_appear_as),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(8.dp))
            InputChip(
                selected = false,
                onClick = { showNameSheet = true },
                label = { Text(displayName.ifBlank { stringResource(R.string.lt_choose_a_name) }) },
                trailingIcon = {
                    Icon(
                        painterResource(R.drawable.edit),
                        contentDescription = stringResource(R.string.lt_edit_name),
                        modifier = Modifier.size(18.dp),
                    )
                },
            )
        }
    }

    if (showNameSheet) {
        DisplayNameSheet(
            initialName = displayName,
            onDismiss = {
                showNameSheet = false
                actionAwaitingName = null
            },
            onConfirm = { name ->
                showNameSheet = false
                val action = actionAwaitingName
                actionAwaitingName = null
                if (action != null) perform(action, name) else savedName = name
            },
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun StartRoomCard(
    trackTitle: String?,
    trackArtist: String?,
    thumbnailUrl: String?,
    isStarting: Boolean,
    enabled: Boolean,
    onStart: () -> Unit,
) {
    RoomCard {
        SectionHeader(title = stringResource(R.string.lt_start_a_room))
        if (trackTitle != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TrackArtwork(url = thumbnailUrl, size = 56.dp)
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(trackTitle, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (!trackArtist.isNullOrBlank()) {
                        Text(
                            text = trackArtist,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        } else {
            Text(
                text = stringResource(R.string.lt_start_nothing_playing),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(16.dp))
        Button(
            onClick = onStart,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth().height(56.dp),
        ) {
            ProgressLabel(
                loading = isStarting,
                label = stringResource(R.string.lt_start_room),
                loadingLabel = stringResource(R.string.lt_starting),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun JoinRoomCard(
    code: String,
    onCodeChange: (String) -> Unit,
    request: RoomRequest?,
    declined: StartNotice.JoinDeclined?,
    declinedText: String?,
    enabled: Boolean,
    onJoin: () -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    RoomCard {
        SectionHeader(title = stringResource(R.string.lt_join_a_room))
        if (request is RoomRequest.Joining && request.awaitingApproval) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LoadingIndicator(modifier = Modifier.size(40.dp))
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(stringResource(R.string.lt_asking_host), style = MaterialTheme.typography.bodyLarge)
                    Text(
                        text = stringResource(R.string.lt_room_code_label, RoomCodeInput.display(request.roomCode)),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onCancel) { Text(stringResource(android.R.string.cancel)) }
            return@RoomCard
        }

        RoomCodeField(
            value = code,
            onValueChange = onCodeChange,
            onSubmit = onJoin,
            enabled = request == null,
            isError = declined != null,
        )
        // Only the clipboard's type is checked up front; reading it waits for a tap, so Android
        // never shows its "pasted from clipboard" notice unasked.
        val clipboard = remember(context) { context.getSystemService(ClipboardManager::class.java) }
        val hasText = clipboard?.primaryClipDescription?.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) == true
        if (hasText && code.isEmpty() && request == null) {
            AssistChip(
                onClick = {
                    val pasted = clipboard?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
                    RoomCodeInput.fromClipboard(pasted)?.let(onCodeChange)
                },
                label = { Text(stringResource(R.string.lt_paste_code)) },
                leadingIcon = { Icon(painterResource(R.drawable.content_copy), contentDescription = null, modifier = Modifier.size(18.dp)) },
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        if (declinedText != null) {
            Spacer(Modifier.height(8.dp))
            NoticeCard(text = declinedText, isError = true)
        }
        Spacer(Modifier.height(16.dp))
        FilledTonalButton(
            onClick = onJoin,
            enabled = enabled && RoomCodes.isValid(code),
            modifier = Modifier.fillMaxWidth().height(56.dp),
        ) {
            ProgressLabel(
                loading = request is RoomRequest.Joining,
                label = stringResource(R.string.join),
                loadingLabel = stringResource(R.string.lt_joining),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ProgressLabel(
    loading: Boolean,
    label: String,
    loadingLabel: String,
) {
    AnimatedContent(targetState = loading, label = "buttonLabel") { isLoading ->
        if (isLoading) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LoadingIndicator(modifier = Modifier.size(20.dp), color = LocalContentColor.current)
                Spacer(Modifier.width(8.dp))
                Text(loadingLabel)
            }
        } else {
            Text(label)
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Room screen
// ---------------------------------------------------------------------------------------------

@Composable
private fun RoomContent(
    room: RoomUi,
    manager: ListenTogetherManager,
    feedback: ListenTogetherFeedback?,
    contentPadding: PaddingValues,
    onOpenSearch: () -> Unit,
    onInvite: () -> Unit,
    header: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val progress = rememberPlaybackProgress()
    var showMembers by rememberSaveable { mutableStateOf(false) }
    var showVolume by rememberSaveable { mutableStateOf(false) }
    var makeHostUserId by rememberSaveable { mutableStateOf<String?>(null) }
    var blockUserId by rememberSaveable { mutableStateOf<String?>(null) }

    LazyColumn(
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item(key = "header", contentType = "header") { header() }
        room.banner?.let { banner ->
            item(key = "banner", contentType = "banner") {
                RoomBannerCard(
                    banner = banner,
                    hostName = room.hostName,
                    isHost = room.isHost,
                    onRetry = manager::forceReconnect,
                    onLeave = manager::leaveRoom,
                    modifier = Modifier.animateItem(),
                )
            }
        }
        if (feedback?.becameHost == true) {
            item(key = "becameHost", contentType = "becameHost") {
                Box(Modifier.animateItem()) { BecameHostCard(onDismiss = feedback::dismissBecameHost) }
            }
        }
        item(key = "nowPlaying", contentType = "nowPlaying") {
            RoomNowPlayingCard(room = room, progress = progress)
        }
        if (!room.isHost) {
            item(key = "guestActions", contentType = "guestActions") {
                GuestActionsRow(onSuggest = onOpenSearch, onVolume = { showVolume = true })
            }
        }
        item(key = "members", contentType = "members") {
            MembersSection(members = room.members, onShowAll = { showMembers = true })
        }
        if (room.joinRequests.isNotEmpty() || room.suggestions.isNotEmpty()) {
            item(key = "needsYou", contentType = "needsYou") {
                Box(Modifier.animateItem()) {
                    NeedsYouCard(
                        requests = room.joinRequests,
                        suggestions = room.suggestions,
                        onLetIn = {
                            haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                            manager.approveJoin(it.userId)
                        },
                        onDecline = { manager.rejectJoin(it.userId) },
                        onAdd = {
                            haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                            manager.approveSuggestion(it.id)
                        },
                        onSkip = { manager.rejectSuggestion(it.id) },
                    )
                }
            }
        }
        if (room.ownSuggestions.isNotEmpty()) {
            item(key = "ownSuggestions", contentType = "ownSuggestions") {
                Box(Modifier.animateItem()) { YourSuggestionsSection(suggestions = room.ownSuggestions, hostName = room.hostName) }
            }
        }
        if (room.upNext.isNotEmpty()) {
            item(key = "upNext", contentType = "upNext") {
                UpNextSection(upNext = room.upNext, remaining = room.upNextRemaining)
            }
        }
        if (room.isAlone) {
            item(key = "alone", contentType = "alone") {
                Box(Modifier.animateItem()) { AloneCard(onInvite = onInvite) }
            }
        }
    }

    if (showMembers) {
        MembersSheet(
            room = room,
            onDismiss = { showMembers = false },
            onMakeHost = { makeHostUserId = it.userId },
            onRemove = { member ->
                manager.kickUser(member.userId)
                feedback?.announce(context.getString(R.string.lt_member_removed, member.name))
            },
            onRemoveAndBlock = { blockUserId = it.userId },
            onInvite = {
                showMembers = false
                onInvite()
            },
        )
    }
    if (showVolume) {
        GuestVolumeSheet(hostName = room.hostName, onDismiss = { showVolume = false })
    }
    room.members.firstOrNull { it.userId == makeHostUserId }?.let { member ->
        MakeHostDialog(
            member = member,
            onConfirm = {
                makeHostUserId = null
                showMembers = false
                manager.transferHost(member.userId)
            },
            onDismiss = { makeHostUserId = null },
        )
    }
    room.members.firstOrNull { it.userId == blockUserId }?.let { member ->
        BlockMemberDialog(
            member = member,
            onConfirm = {
                blockUserId = null
                manager.blockAndKickUser(member.userId, member.name)
                feedback?.announce(context.getString(R.string.lt_member_blocked, member.name))
            },
            onDismiss = { blockUserId = null },
        )
    }
}

@Composable
private fun NotConfiguredContent() {
    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize().padding(24.dp)) {
        Text(
            text = stringResource(R.string.listen_together_not_configured),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}
