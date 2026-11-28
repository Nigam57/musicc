/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.component.listentogether

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.metrolist.music.LocalPlayerConnection
import com.metrolist.music.R
import com.metrolist.music.constants.ListenTogetherSyncVolumeKey
import com.metrolist.music.listentogether.ListenTogetherLinks
import com.metrolist.music.ui.component.DefaultDialog
import com.metrolist.music.ui.component.VolumeSlider
import com.metrolist.music.utils.rememberPreference

/** Matches the server's username limit. */
const val MAX_DISPLAY_NAME_LENGTH = 32

@Composable
private fun SheetTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleLarge,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp).semantics { heading() },
    )
}

// ---------------------------------------------------------------------------------------------
// Members
// ---------------------------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MembersSheet(
    room: RoomUi,
    onDismiss: () -> Unit,
    onMakeHost: (MemberUi) -> Unit,
    onRemove: (MemberUi) -> Unit,
    onRemoveAndBlock: (MemberUi) -> Unit,
    onInvite: () -> Unit,
) {
    var expandedUserId by rememberSaveable { mutableStateOf<String?>(null) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        SheetTitle(stringResource(R.string.lt_listening_count, room.members.size))
        LazyColumn(modifier = Modifier.navigationBarsPadding()) {
            items(room.members, key = { it.userId }, contentType = { "member" }) { member ->
                val canManage = room.isHost && !member.isYou
                Column(modifier = Modifier.animateItem()) {
                    ListItem(
                        headlineContent = { Text(memberDisplayName(member)) },
                        supportingContent = { Text(memberSheetStatus(member)) },
                        leadingContent = { MemberAvatar(member = member, size = 40.dp) },
                        trailingContent =
                            if (member.isHost) {
                                { Text(stringResource(R.string.host_label), style = MaterialTheme.typography.labelLarge) }
                            } else {
                                null
                            },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                        modifier =
                            if (canManage) {
                                Modifier.clickable(
                                    onClickLabel = stringResource(R.string.lt_manage_member, member.name),
                                    role = Role.Button,
                                ) { expandedUserId = if (expandedUserId == member.userId) null else member.userId }
                            } else {
                                Modifier
                            },
                    )
                    AnimatedVisibility(
                        visible = canManage && expandedUserId == member.userId,
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut(),
                    ) {
                        Column(modifier = Modifier.padding(start = 56.dp)) {
                            SheetAction(R.drawable.crown, stringResource(R.string.lt_make_host, member.name)) { onMakeHost(member) }
                            SheetAction(R.drawable.remove, stringResource(R.string.lt_remove_from_room)) {
                                expandedUserId = null
                                onRemove(member)
                            }
                            SheetAction(R.drawable.lock, stringResource(R.string.lt_remove_and_block)) { onRemoveAndBlock(member) }
                        }
                    }
                }
            }
            item(key = "invite", contentType = "invite") {
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                SheetAction(R.drawable.share, stringResource(R.string.lt_invite_people), onClick = onInvite)
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

@Composable
private fun memberSheetStatus(member: MemberUi): String =
    when (member.status) {
        MemberStatus.RECONNECTING -> stringResource(R.string.listen_together_reconnecting)
        MemberStatus.LOADING -> stringResource(R.string.lt_member_loading)
        MemberStatus.LISTENING -> stringResource(R.string.lt_member_listening)
    }

@Composable
private fun SheetAction(
    icon: Int,
    label: String,
    onClick: () -> Unit,
) {
    ListItem(
        headlineContent = { Text(label) },
        leadingContent = { Icon(painterResource(icon), contentDescription = null) },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.heightIn(min = 56.dp).clickable(role = Role.Button, onClick = onClick),
    )
}

@Composable
fun MakeHostDialog(
    member: MemberUi,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    DefaultDialog(
        onDismiss = onDismiss,
        icon = { Icon(painterResource(R.drawable.crown), contentDescription = null) },
        title = { Text(stringResource(R.string.lt_make_host_title, member.name)) },
        buttons = {
            TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
            TextButton(onClick = onConfirm) { Text(stringResource(R.string.lt_make_host_confirm)) }
        },
    ) {
        Text(stringResource(R.string.lt_make_host_body, member.name), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
fun BlockMemberDialog(
    member: MemberUi,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    DefaultDialog(
        onDismiss = onDismiss,
        icon = { Icon(painterResource(R.drawable.lock), contentDescription = null) },
        title = { Text(stringResource(R.string.lt_block_title, member.name)) },
        buttons = {
            TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
            TextButton(onClick = onConfirm) { Text(stringResource(R.string.lt_remove_and_block)) }
        },
    ) {
        Text(stringResource(R.string.lt_block_body, member.name), style = MaterialTheme.typography.bodyMedium)
    }
}

// ---------------------------------------------------------------------------------------------
// Invite
// ---------------------------------------------------------------------------------------------

private fun Context.copyToClipboard(
    label: String,
    text: String,
) {
    getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(label, text))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InviteSheet(
    roomCode: String,
    title: String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val feedback = LocalListenTogetherFeedback.current
    val link = remember(roomCode) { ListenTogetherLinks.inviteUrl(roomCode) }
    val copiedMessage = stringResource(R.string.copied_to_clipboard)
    val shareText = stringResource(R.string.lt_share_text, link)
    // Android 13+ confirms clipboard writes itself.
    val announceCopy = { if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) feedback?.announce(copiedMessage) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 16.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 24.dp).semantics { heading() },
            )
            Spacer(Modifier.height(16.dp))
            QrCode(text = link, contentDescription = stringResource(R.string.lt_qr_description))
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.lt_scan_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(24.dp))
            Text(
                text = stringResource(R.string.listen_together_room_code),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val spokenCode = RoomCodeInput.spoken(roomCode)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = RoomCodeInput.display(roomCode),
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.semantics { contentDescription = spokenCode },
                )
                IconButton(onClick = {
                    context.copyToClipboard(roomCode, roomCode)
                    announceCopy()
                }) {
                    Icon(painterResource(R.drawable.content_copy), contentDescription = stringResource(R.string.copy_code))
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
            ) {
                FilledTonalButton(
                    onClick = {
                        context.copyToClipboard(link, link)
                        announceCopy()
                    },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) {
                    Icon(painterResource(R.drawable.link), contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.copy_link))
                }
                Button(
                    onClick = {
                        val send =
                            Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, shareText)
                            }
                        context.startActivity(Intent.createChooser(send, null))
                    },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) {
                    Icon(painterResource(R.drawable.share), contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.lt_share_link))
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Guest volume
// ---------------------------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GuestVolumeSheet(
    hostName: String,
    onDismiss: () -> Unit,
) {
    val playerConnection = LocalPlayerConnection.current ?: return
    val volume by playerConnection.service.playerVolume.collectAsStateWithLifecycle()
    var followHost by rememberPreference(ListenTogetherSyncVolumeKey, defaultValue = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(modifier = Modifier.navigationBarsPadding().padding(horizontal = 24.dp).padding(bottom = 16.dp)) {
            Text(
                text = stringResource(R.string.lt_volume),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(vertical = 8.dp).semantics { heading() },
            )
            VolumeSlider(
                value = volume,
                onValueChange = { playerConnection.service.playerVolume.value = it },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .clickable(role = Role.Switch) { followHost = !followHost },
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.lt_follow_host_volume, hostName), style = MaterialTheme.typography.bodyLarge)
                    Text(
                        text = stringResource(R.string.lt_follow_host_volume_desc),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = followHost, onCheckedChange = null)
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Display name
// ---------------------------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DisplayNameSheet(
    initialName: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf(initialName) }
    val trimmed = name.trim()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(modifier = Modifier.navigationBarsPadding().padding(horizontal = 24.dp).padding(bottom = 16.dp)) {
            Text(
                text = stringResource(R.string.lt_name_sheet_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(vertical = 8.dp).semantics { heading() },
            )
            Text(
                text = stringResource(R.string.lt_name_sheet_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(MAX_DISPLAY_NAME_LENGTH) },
                label = { Text(stringResource(R.string.lt_display_name)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (trimmed.isNotEmpty()) onConfirm(trimmed) }),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = { onConfirm(trimmed) },
                enabled = trimmed.isNotEmpty(),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.lt_continue))
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Leave
// ---------------------------------------------------------------------------------------------

/**
 * Confirms leaving. A host with listeners hands the room to [nextHost] (the longest-connected
 * member) before leaving; a host alone ends the room.
 */
@Composable
fun LeaveRoomDialog(
    room: RoomUi,
    onDismiss: () -> Unit,
    onLeave: () -> Unit,
    onHandOverAndLeave: (MemberUi) -> Unit,
) {
    val others = room.members.filter { !it.isYou }
    val nextHost = others.firstOrNull { it.status != MemberStatus.RECONNECTING } ?: others.firstOrNull()
    val title: String
    val body: String
    val confirmLabel: String
    when {
        !room.isHost -> {
            title =
                if (room.hostName.isBlank()) stringResource(R.string.lt_leave_room_title) else stringResource(R.string.lt_leave_room_of, room.hostName)
            body = stringResource(R.string.lt_leave_guest_body)
            confirmLabel = stringResource(R.string.lt_leave)
        }
        nextHost == null -> {
            title = stringResource(R.string.lt_end_room_title)
            body = stringResource(R.string.lt_end_room_body)
            confirmLabel = stringResource(R.string.lt_end_room)
        }
        else -> {
            title = stringResource(R.string.lt_leave_your_room_title)
            body =
                pluralStringResource(R.plurals.lt_still_listening, others.size, others.size) + " " +
                stringResource(R.string.lt_will_become_host, nextHost.name)
            confirmLabel = stringResource(R.string.lt_hand_over_and_leave)
        }
    }
    DefaultDialog(
        onDismiss = onDismiss,
        title = { Text(title) },
        horizontalAlignment = Alignment.Start,
        buttons = {
            TextButton(onClick = onDismiss) { Text(stringResource(if (room.isHost) android.R.string.cancel else R.string.lt_stay)) }
            TextButton(
                onClick = {
                    if (room.isHost && nextHost != null) onHandOverAndLeave(nextHost) else onLeave()
                },
            ) { Text(confirmLabel) }
        },
    ) {
        Text(body, style = MaterialTheme.typography.bodyMedium)
    }
}
