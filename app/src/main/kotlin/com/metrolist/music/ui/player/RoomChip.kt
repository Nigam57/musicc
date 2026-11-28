/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Badge
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.metrolist.music.LocalListenTogetherManager
import com.metrolist.music.R
import com.metrolist.music.listentogether.RoomRole
import com.metrolist.music.ui.component.listentogether.AvatarStack
import com.metrolist.music.ui.component.listentogether.RoomChipUi
import com.metrolist.music.ui.component.listentogether.RoomStatus
import com.metrolist.music.ui.component.listentogether.rememberRoomChipUi
import com.metrolist.music.ui.component.listentogether.roomStatusText

/**
 * Compact room indicator for the full player's header. Tapping it opens the room. Renders
 * nothing outside a room.
 */
@Composable
fun RoomChip(
    onClick: () -> Unit,
    contentColor: Color,
    modifier: Modifier = Modifier,
) {
    val manager = LocalListenTogetherManager.current ?: return
    val chip by rememberRoomChipUi(manager)
    val ui = chip ?: return
    val label = roomChipLabel(ui)
    val requestsDescription =
        if (ui.pendingRequests > 0) {
            pluralStringResource(R.plurals.lt_people_want_to_join, ui.pendingRequests, ui.pendingRequests)
        } else {
            null
        }

    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = contentColor.copy(alpha = 0.12f),
        contentColor = contentColor,
        modifier =
            modifier
                .minimumInteractiveComponentSize()
                .heightIn(min = 32.dp)
                .semantics(mergeDescendants = true) {
                    contentDescription = listOfNotNull(label, requestsDescription).joinToString(". ")
                    role = Role.Button
                },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(start = 6.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
        ) {
            AvatarStack(names = ui.avatarNames, avatarSize = 20.dp)
            AnimatedContent(
                targetState = label,
                transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(200)) },
                label = "roomChipLabel",
            ) { text ->
                Text(
                    text = text,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (ui.pendingRequests > 0) {
                Badge { Text(ui.pendingRequests.toString()) }
            }
        }
    }
}

@Composable
private fun roomChipLabel(ui: RoomChipUi): String =
    when (val status = ui.status) {
        RoomStatus.InSync,
        RoomStatus.Paused,
        RoomStatus.NothingPlaying,
        RoomStatus.LoadingForYou,
        ->
            if (ui.isHost) {
                stringResource(R.string.lt_chip_your_room, ui.memberCount)
            } else {
                stringResource(R.string.lt_chip_room_of, ui.hostName, ui.memberCount)
            }
        RoomStatus.HostOffline -> stringResource(R.string.lt_host_reconnecting, ui.hostName)
        RoomStatus.TrackUnavailable -> stringResource(R.string.lt_skipping_for_you)
        else -> roomStatusText(status, ui.isHost, ui.hostName)
    }

/** 12dp room glyph for the mini player's artist line; its description joins the merged semantics. */
@Composable
fun RoomGlyph(
    tint: Color,
    modifier: Modifier = Modifier,
) {
    if (rememberListenTogetherRole() == RoomRole.NONE) return
    val hostName = rememberRoomHostName()
    Icon(
        painter = painterResource(R.drawable.group),
        contentDescription =
            hostName?.let { stringResource(R.string.lt_listening_in_room_of, it) }
                ?: stringResource(R.string.lt_listening_together),
        tint = tint,
        modifier = modifier.padding(end = 4.dp).size(12.dp),
    )
}
