/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.component.listentogether

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.C
import coil3.compose.AsyncImage
import com.metrolist.music.LocalPlayerConnection
import com.metrolist.music.R
import com.metrolist.music.listentogether.OwnSuggestion
import com.metrolist.music.ui.utils.resize
import com.metrolist.music.utils.makeTimeString
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine

// ---------------------------------------------------------------------------------------------
// Status text
// ---------------------------------------------------------------------------------------------

@Composable
fun roomStatusText(
    status: RoomStatus,
    isHost: Boolean,
    hostName: String,
): String =
    when (status) {
        RoomStatus.InSync ->
            if (isHost) stringResource(R.string.lt_status_in_sync) else stringResource(R.string.lt_status_host_playing, hostName)
        RoomStatus.Paused ->
            if (isHost) stringResource(R.string.lt_status_paused) else stringResource(R.string.lt_status_host_paused, hostName)
        RoomStatus.NothingPlaying ->
            if (isHost) stringResource(R.string.lt_status_play_something) else stringResource(R.string.lt_status_waiting_for_host_to_play, hostName)
        RoomStatus.LoadingForYou -> stringResource(R.string.lt_status_loading)
        is RoomStatus.WaitingFor ->
            when {
                status.count == 1 -> stringResource(R.string.lt_status_waiting_for_one, status.names[0])
                status.count == 2 && status.names.size == 2 -> stringResource(R.string.lt_status_waiting_for_two, status.names[0], status.names[1])
                else -> pluralStringResource(R.plurals.lt_status_waiting_for_many, status.count, status.count)
            }
        RoomStatus.Reconnecting -> stringResource(R.string.listen_together_reconnecting)
        RoomStatus.Offline -> stringResource(R.string.lt_status_offline)
        RoomStatus.Disconnected -> stringResource(R.string.listen_together_disconnected)
        RoomStatus.HostOffline -> stringResource(R.string.lt_status_host_offline, hostName)
        RoomStatus.TrackUnavailable -> stringResource(R.string.lt_status_track_unavailable)
    }

/** A stable key per status kind, so the status line animates on kind changes, not on every name. */
private val RoomStatus.kind: Int
    get() =
        when (this) {
            RoomStatus.InSync -> 0
            RoomStatus.Paused -> 1
            RoomStatus.NothingPlaying -> 2
            RoomStatus.LoadingForYou -> 3
            is RoomStatus.WaitingFor -> 4
            RoomStatus.Reconnecting -> 5
            RoomStatus.Offline -> 6
            RoomStatus.Disconnected -> 7
            RoomStatus.HostOffline -> 8
            RoomStatus.TrackUnavailable -> 9
        }

// ---------------------------------------------------------------------------------------------
// Progress, read in the draw phase only
// ---------------------------------------------------------------------------------------------

@Stable
class PlaybackProgress {
    var positionMs by mutableLongStateOf(0L)
        internal set
    var durationMs by mutableLongStateOf(0L)
        internal set

    val fraction: Float
        get() {
            val duration = durationMs
            return if (duration > 0) (positionMs.toFloat() / duration).coerceIn(0f, 1f) else 0f
        }
}

/** The local player's position, sampled only while the screen is started and playback runs. */
@Composable
fun rememberPlaybackProgress(): PlaybackProgress {
    val playerConnection = LocalPlayerConnection.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val progress = remember { PlaybackProgress() }
    LaunchedEffect(playerConnection, lifecycleOwner) {
        val connection = playerConnection ?: return@LaunchedEffect
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            combine(connection.isPlaying, connection.mediaMetadata) { playing, _ -> playing }.collectLatest { playing ->
                do {
                    val player = connection.player
                    progress.positionMs = player.currentPosition.coerceAtLeast(0L)
                    progress.durationMs = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L
                    if (playing) delay(PROGRESS_SAMPLE_MS)
                } while (playing)
            }
        }
    }
    return progress
}

private const val PROGRESS_SAMPLE_MS = 500L

@Composable
private fun ProgressLine(
    progress: PlaybackProgress,
    modifier: Modifier = Modifier,
) {
    val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
    val activeColor = MaterialTheme.colorScheme.primary
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .height(4.dp)
                .drawBehind {
                    val radius = CornerRadius(size.height / 2)
                    drawRoundRect(trackColor, cornerRadius = radius)
                    drawRoundRect(activeColor, size = Size(size.width * progress.fraction, size.height), cornerRadius = radius)
                },
    )
}

@Composable
private fun ProgressTimes(progress: PlaybackProgress) {
    // Recomposes once per second at most, and only this row.
    val elapsedSeconds by remember(progress) { derivedStateOf { progress.positionMs / 1000 } }
    val durationMs = progress.durationMs
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = makeTimeString(elapsedSeconds * 1000),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.weight(1f))
        if (durationMs > 0) {
            Text(
                text = makeTimeString(durationMs),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Building blocks
// ---------------------------------------------------------------------------------------------

@Composable
fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    action: (@Composable RowScope.() -> Unit)? = null,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.fillMaxWidth().heightIn(min = 48.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        action?.invoke(this)
    }
}

/** A flat, tonal card in the style of the setup wizard. */
@Composable
fun RoomCard(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    content: @Composable () -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = color,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp)) { content() }
    }
}

@Composable
fun TrackArtwork(
    url: String?,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val pixels = with(density) { size.roundToPx() }
    val model = remember(url, pixels) { url?.resize(pixels, pixels) }
    Box(
        modifier =
            modifier
                .size(size)
                .clip(MaterialTheme.shapes.large)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
    ) {
        if (model != null) {
            AsyncImage(
                model = model,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(size),
            )
        } else {
            Icon(
                painter = painterResource(R.drawable.music_note),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.Center),
            )
        }
    }
}

/** A member's initial in a tonal circle; the host gets the primary container. */
@Composable
fun InitialAvatar(
    name: String,
    size: Dp,
    modifier: Modifier = Modifier,
    emphasized: Boolean = false,
) {
    val container = if (emphasized) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.secondaryContainer
    val content = if (emphasized) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSecondaryContainer
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.size(size).clip(CircleShape).background(container),
    ) {
        Text(
            text = name.trim().take(1).uppercase(),
            style = if (size >= 40.dp) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelSmall,
            color = content,
        )
    }
}

/** Up to three overlapping initials, used by the player's room chip. */
@Composable
fun AvatarStack(
    names: List<String>,
    avatarSize: Dp,
    modifier: Modifier = Modifier,
) {
    val overlap = avatarSize / 3
    Row(modifier = modifier) {
        names.forEachIndexed { index, name ->
            InitialAvatar(
                name = name,
                size = avatarSize,
                emphasized = index == 0,
                modifier =
                    Modifier
                        .offset(x = -overlap * index)
                        .padding(1.dp),
            )
        }
    }
}

@Composable
private fun memberStatusText(member: MemberUi): String =
    when (member.status) {
        MemberStatus.RECONNECTING -> stringResource(R.string.listen_together_reconnecting)
        MemberStatus.LOADING -> stringResource(R.string.lt_member_loading)
        MemberStatus.LISTENING -> stringResource(R.string.lt_member_listening)
    }

@Composable
fun memberDisplayName(member: MemberUi): String =
    if (member.isYou) stringResource(R.string.lt_member_you, member.name) else member.name

/** Spoken summary of a member, e.g. "Ana, host, listening". */
@Composable
fun memberDescription(member: MemberUi): String =
    listOfNotNull(
        memberDisplayName(member),
        if (member.isHost) stringResource(R.string.host_label) else null,
        memberStatusText(member),
    ).joinToString(", ")

@Composable
fun MemberAvatar(
    member: MemberUi,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    val alpha by animateFloatAsState(
        targetValue = if (member.status == MemberStatus.RECONNECTING) 0.38f else 1f,
        animationSpec = tween(200),
        label = "memberAlpha",
    )
    Box(modifier = modifier.size(size)) {
        InitialAvatar(
            name = member.name,
            size = size,
            emphasized = member.isHost,
            modifier = Modifier.graphicsLayer { this.alpha = alpha },
        )
        val badge =
            when {
                member.status == MemberStatus.RECONNECTING -> R.drawable.offline
                member.isHost -> R.drawable.crown
                else -> null
            }
        if (badge != null) {
            Box(
                contentAlignment = Alignment.Center,
                modifier =
                    Modifier
                        .align(Alignment.BottomEnd)
                        .size(size / 2.6f)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                Icon(
                    painter = painterResource(badge),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(size / 4f),
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Room screen sections
// ---------------------------------------------------------------------------------------------

/** The hero of the room screen: what everyone hears. No transport controls; the player owns those. */
@Composable
fun RoomNowPlayingCard(
    room: RoomUi,
    progress: PlaybackProgress,
    modifier: Modifier = Modifier,
) {
    RoomCard(modifier = modifier) {
        val track = room.nowPlaying
        Row(verticalAlignment = Alignment.CenterVertically) {
            TrackArtwork(url = track?.thumbnailUrl, size = 96.dp)
            Spacer(Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track?.title ?: stringResource(R.string.lt_nothing_playing),
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (track != null && track.artist.isNotBlank()) {
                    Text(
                        text = track.artist,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (track?.suggestedBy != null) {
                    Text(
                        text = stringResource(R.string.lt_suggested_by, track.suggestedBy),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (track != null) {
            Spacer(Modifier.height(16.dp))
            ProgressLine(progress)
            Spacer(Modifier.height(4.dp))
            ProgressTimes(progress)
        }
        Spacer(Modifier.height(8.dp))
        RoomStatusLine(room)
    }
}

@Composable
private fun RoomStatusLine(room: RoomUi) {
    val text = roomStatusText(room.status, room.isHost, room.hostName)
    val isProblem =
        room.status is RoomStatus.Reconnecting ||
            room.status is RoomStatus.Offline ||
            room.status is RoomStatus.Disconnected ||
            room.status is RoomStatus.HostOffline ||
            room.status is RoomStatus.TrackUnavailable
    AnimatedContent(
        targetState = room.status.kind,
        transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(200)) },
        label = "roomStatus",
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = if (isProblem) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
fun RoomBannerCard(
    banner: RoomBanner,
    hostName: String,
    isHost: Boolean,
    onRetry: () -> Unit,
    onLeave: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isError = banner == RoomBanner.DISCONNECTED
    val container = if (isError) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer
    val content = if (isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer
    Surface(
        shape = MaterialTheme.shapes.large,
        color = container,
        contentColor = content,
        modifier =
            modifier
                .fillMaxWidth()
                .semantics { liveRegion = if (isError) LiveRegionMode.Assertive else LiveRegionMode.Polite },
    ) {
        Column(modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Icon(
                    painter = painterResource(if (banner == RoomBanner.OFFLINE) R.drawable.offline else R.drawable.warning),
                    contentDescription = null,
                    modifier = Modifier.padding(top = 2.dp).size(20.dp),
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    text =
                        when (banner) {
                            RoomBanner.OFFLINE -> stringResource(R.string.lt_banner_offline)
                            RoomBanner.RECONNECTING -> stringResource(R.string.lt_banner_reconnecting)
                            RoomBanner.DISCONNECTED ->
                                if (isHost || hostName.isBlank()) {
                                    stringResource(R.string.lt_banner_disconnected_own)
                                } else {
                                    stringResource(R.string.lt_banner_disconnected, hostName)
                                }
                        },
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                )
            }
            if (banner != RoomBanner.OFFLINE) {
                Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                    if (banner == RoomBanner.DISCONNECTED) {
                        TextButton(onClick = onLeave) { Text(stringResource(R.string.leave_room)) }
                    }
                    TextButton(onClick = onRetry) {
                        Text(stringResource(if (banner == RoomBanner.DISCONNECTED) R.string.retry else R.string.lt_try_now))
                    }
                }
            } else {
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

@Composable
fun BecameHostCard(onDismiss: () -> Unit) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 16.dp, bottom = 4.dp)) {
            Text(stringResource(R.string.lt_became_host_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.lt_became_host_body), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(end = 8.dp))
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.lt_got_it)) }
            }
        }
    }
}

@Composable
fun GuestActionsRow(
    onSuggest: () -> Unit,
    onVolume: () -> Unit,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        FilledTonalButton(onClick = onSuggest, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
            Icon(painterResource(R.drawable.add), contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.lt_suggest_a_song), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        FilledTonalButton(onClick = onVolume, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
            Icon(painterResource(R.drawable.volume_up), contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.lt_volume), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun MembersSection(
    members: List<MemberUi>,
    onShowAll: () -> Unit,
) {
    Column {
        SectionHeader(title = stringResource(R.string.lt_listening_count, members.size)) {
            TextButton(onClick = onShowAll) { Text(stringResource(R.string.lt_all)) }
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(members, key = { it.userId }, contentType = { "member" }) { member ->
                val description = memberDescription(member)
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier =
                        Modifier
                            .animateItem()
                            .width(64.dp)
                            .clip(MaterialTheme.shapes.medium)
                            .clickable(onClick = onShowAll)
                            .padding(vertical = 4.dp)
                            .semantics(mergeDescendants = true) { contentDescription = description },
                ) {
                    MemberAvatar(member = member, size = 48.dp)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = if (member.isYou) stringResource(R.string.you_label) else member.name,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text =
                            when {
                                member.status == MemberStatus.RECONNECTING -> stringResource(R.string.listen_together_reconnecting)
                                member.isHost -> stringResource(R.string.host_label)
                                else -> ""
                            },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/** Join requests and suggestions waiting on the host. Absent, not empty, when there are none. */
@Composable
fun NeedsYouCard(
    requests: List<JoinRequestUi>,
    suggestions: List<SuggestionUi>,
    onLetIn: (JoinRequestUi) -> Unit,
    onDecline: (JoinRequestUi) -> Unit,
    onAdd: (SuggestionUi) -> Unit,
    onSkip: (SuggestionUi) -> Unit,
) {
    Column {
        SectionHeader(title = stringResource(R.string.lt_needs_you))
        RoomCard(color = MaterialTheme.colorScheme.secondaryContainer) {
            requests.forEachIndexed { index, request ->
                if (index > 0) Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    InitialAvatar(name = request.name, size = 40.dp)
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = stringResource(R.string.lt_wants_to_join, request.name),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                    TextButton(onClick = { onDecline(request) }) { Text(stringResource(R.string.lt_decline)) }
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = { onLetIn(request) }) { Text(stringResource(R.string.lt_let_in)) }
                }
            }
            suggestions.forEachIndexed { index, suggestion ->
                if (index > 0 || requests.isNotEmpty()) Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TrackArtwork(url = suggestion.track.thumbnailUrl, size = 40.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = suggestion.track.title,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = stringResource(R.string.lt_suggested_by, suggestion.fromName),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                    TextButton(onClick = { onSkip(suggestion) }) { Text(stringResource(R.string.lt_skip_it)) }
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = { onAdd(suggestion) }) { Text(stringResource(R.string.lt_add)) }
                }
            }
        }
    }
}

@Composable
fun YourSuggestionsSection(
    suggestions: List<OwnSuggestionUi>,
    hostName: String,
) {
    Column {
        SectionHeader(title = stringResource(R.string.lt_your_suggestions))
        suggestions.forEach { suggestion ->
            TrackRow(
                track = suggestion.track,
                supporting =
                    when (suggestion.outcome) {
                        OwnSuggestion.Outcome.PENDING -> stringResource(R.string.lt_suggestion_waiting_for, hostName)
                        OwnSuggestion.Outcome.ADDED -> stringResource(R.string.lt_suggestion_outcome_added)
                        OwnSuggestion.Outcome.NOT_ADDED -> stringResource(R.string.lt_suggestion_outcome_not_added)
                    },
            )
        }
    }
}

@Composable
fun UpNextSection(
    upNext: List<TrackUi>,
    remaining: Int,
) {
    Column {
        SectionHeader(title = stringResource(R.string.lt_up_next))
        upNext.forEach { track ->
            TrackRow(
                track = track,
                supporting =
                    listOfNotNull(
                        track.artist.takeIf(String::isNotBlank),
                        track.suggestedBy?.let { stringResource(R.string.lt_suggested_by, it) },
                    ).joinToString(" · "),
            )
        }
        if (remaining > 0) {
            Text(
                text = pluralStringResource(R.plurals.lt_more_tracks, remaining, remaining),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun TrackRow(
    track: TrackUi,
    supporting: String,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(vertical = 4.dp)
                .semantics(mergeDescendants = true) {},
    ) {
        TrackArtwork(url = track.thumbnailUrl, size = 48.dp)
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = track.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (supporting.isNotBlank()) {
                Text(
                    text = supporting,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
fun AloneCard(onInvite: () -> Unit) {
    RoomCard {
        Text(stringResource(R.string.lt_alone), style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(12.dp))
        FilledTonalButton(onClick = onInvite, modifier = Modifier.heightIn(min = 48.dp)) {
            Icon(painterResource(R.drawable.share), contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.lt_invite_friends))
        }
    }
}

/** An outcome or problem shown inline, e.g. on the Start screen; [onDismiss] adds a close button. */
@Composable
fun NoticeCard(
    text: String,
    isError: Boolean,
    modifier: Modifier = Modifier,
    onDismiss: (() -> Unit)? = null,
) {
    val container = if (isError) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer
    val content = if (isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer
    Surface(
        shape = MaterialTheme.shapes.large,
        color = container,
        contentColor = content,
        modifier =
            modifier
                .fillMaxWidth()
                .semantics { liveRegion = if (isError) LiveRegionMode.Assertive else LiveRegionMode.Polite },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 16.dp, top = 4.dp, bottom = 4.dp, end = if (onDismiss == null) 16.dp else 4.dp),
        ) {
            Icon(
                painter = painterResource(if (isError) R.drawable.error else R.drawable.info),
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(12.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f).padding(vertical = 12.dp),
            )
            if (onDismiss != null) {
                IconButton(onClick = onDismiss) {
                    Icon(painterResource(R.drawable.close), contentDescription = stringResource(R.string.lt_dismiss))
                }
            }
        }
    }
}
