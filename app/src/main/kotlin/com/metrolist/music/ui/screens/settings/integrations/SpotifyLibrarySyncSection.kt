/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.screens.settings.integrations

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.navigation.NavController
import androidx.work.WorkInfo
import com.metrolist.music.LocalDatabase
import com.metrolist.music.R
import com.metrolist.music.playback.SpotifyYouTubeMapper
import com.metrolist.music.spotifysync.ReviewEntry
import com.metrolist.music.spotifysync.SpotifySyncScheduler
import com.metrolist.music.spotifysync.SpotifySyncStore
import com.metrolist.music.spotifysync.SyncProgress
import com.metrolist.music.spotifysync.SyncProgressData
import com.metrolist.music.spotifysync.SyncResult
import com.metrolist.music.spotifysync.SyncStatus
import com.metrolist.music.ui.component.ListDialog
import com.metrolist.music.ui.component.PreferenceEntry
import com.metrolist.music.ui.component.YouTubeMatchDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.NumberFormat

/**
 * Live state of the background Spotify library sync: progress while it runs, the last result,
 * a "sign in again" prompt when the session expired, and the list of matches to review.
 */
@Composable
fun SpotifyLibrarySyncSection(navController: NavController) {
    val context = LocalContext.current
    val database = LocalDatabase.current
    val coroutineScope = rememberCoroutineScope()
    val store = remember(context) { SpotifySyncStore.forContext(context) }
    val numbers = remember { NumberFormat.getIntegerInstance() }

    val workInfo by remember(context) { SpotifySyncScheduler.observe(context) }.collectAsState(initial = null)
    val storeVersion by SpotifySyncStore.changes.collectAsState()
    val workState = workInfo?.state
    val lastResult by produceState<SyncResult?>(null, storeVersion, workState) {
        value = withContext(Dispatchers.IO) { store.readLastResult() }
    }
    val reviewEntries by produceState(emptyList<ReviewEntry>(), storeVersion, workState) {
        value = withContext(Dispatchers.IO) { store.readReview() }
    }
    var showReview by remember { mutableStateOf(false) }

    val running = workState == WorkInfo.State.RUNNING
    val waiting = workState == WorkInfo.State.ENQUEUED || workState == WorkInfo.State.BLOCKED
    val progress = workInfo?.progress?.let(SyncProgressData::fromData)

    if (running || waiting) {
        PreferenceEntry(
            title = {
                Text(
                    text = when {
                        waiting -> stringResource(R.string.spotify_library_sync_waiting)
                        progress == null -> stringResource(R.string.spotify_library_sync_starting)
                        progress.phase == SyncProgress.Phase.FETCHING -> stringResource(
                            R.string.spotify_library_sync_fetching,
                            numbers.format(progress.done),
                            numbers.format(progress.total),
                        )
                        progress.phase == SyncProgress.Phase.SAVING -> stringResource(R.string.spotify_library_sync_saving)
                        else -> stringResource(
                            R.string.spotify_library_sync_progress,
                            numbers.format(progress.done),
                            numbers.format(progress.total),
                        )
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            description = progress?.takeIf { it.phase == SyncProgress.Phase.MATCHING }?.let {
                stringResource(
                    R.string.spotify_library_sync_counts,
                    numbers.format(it.matched),
                    numbers.format(it.needsReview),
                    numbers.format(it.notFound),
                )
            },
            content = {
                val fraction = progress?.takeIf { it.total > 0 }?.let { it.done.toFloat() / it.total }
                if (fraction != null) {
                    LinearProgressIndicator(
                        progress = { fraction.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                }
            },
            icon = { Icon(painterResource(R.drawable.sync), null) },
            trailingContent = {
                TextButton(onClick = { SpotifySyncScheduler.cancel(context) }) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
        if (!notificationsAllowed(context)) {
            PreferenceEntry(
                title = {
                    Text(
                        text = stringResource(R.string.spotify_library_sync_notifications_off),
                        style = MaterialTheme.typography.bodySmall,
                    )
                },
            )
        }
    } else {
        val result = lastResult
        if (result?.status == SyncStatus.AUTH_REQUIRED) {
            PreferenceEntry(
                title = { Text(stringResource(R.string.spotify_library_sync_sign_in_again)) },
                icon = { Icon(painterResource(R.drawable.spotify), null) },
                trailingContent = {
                    OutlinedButton(onClick = { navController.navigate("settings/spotify/login") }) {
                        Text(stringResource(R.string.action_login))
                    }
                },
            )
        }
        PreferenceEntry(
            title = { Text(stringResource(R.string.spotify_library_sync_now)) },
            description = result?.takeIf { it.status != SyncStatus.AUTH_REQUIRED }?.let { describe(it, numbers) }
                ?: if (result == null) stringResource(R.string.spotify_library_sync_never) else null,
            icon = { Icon(painterResource(R.drawable.sync), null) },
            onClick = { SpotifySyncScheduler.enqueue(context) },
        )
    }

    if (reviewEntries.isNotEmpty()) {
        PreferenceEntry(
            title = { Text(stringResource(R.string.spotify_library_sync_review_entry, reviewEntries.size)) },
            description = stringResource(R.string.spotify_library_sync_review_description),
            icon = { Icon(painterResource(R.drawable.spotify), null) },
            onClick = { showReview = true },
        )
    }

    if (showReview) {
        SpotifyMatchReviewDialog(
            entries = reviewEntries,
            onConfirm = { entry, youtubeId, title, artist ->
                coroutineScope.launch(Dispatchers.IO) {
                    SpotifyYouTubeMapper(database).overrideMatch(entry.spotifyId, youtubeId, title, artist)
                    store.removeReview(entry.spotifyId)
                }
            },
            onSkip = { entry ->
                coroutineScope.launch(Dispatchers.IO) {
                    store.addSkipped(entry.spotifyId)
                    store.removeReview(entry.spotifyId)
                }
            },
            onDismiss = { showReview = false },
        )
    }
}

@Composable
private fun describe(result: SyncResult, numbers: NumberFormat): String {
    if (result.status == SyncStatus.FAILED) return stringResource(R.string.spotify_sync_likes_failed)
    val counts = stringResource(
        R.string.spotify_library_sync_last_result,
        numbers.format(result.total),
        numbers.format(result.matched),
        numbers.format(result.needsReview),
    )
    val notFound = if (result.notFound > 0) {
        " · " + stringResource(R.string.spotify_library_sync_not_found, numbers.format(result.notFound))
    } else {
        ""
    }
    val partial = if (result.status == SyncStatus.PARTIAL) {
        " · " + stringResource(R.string.spotify_library_sync_partial)
    } else {
        ""
    }
    return counts + notFound + partial
}

private fun notificationsAllowed(context: android.content.Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

/**
 * Lists matches the sync was unsure about. Each can be confirmed, changed through
 * [YouTubeMatchDialog], or skipped (it is then left unliked and not suggested again).
 */
@Composable
private fun SpotifyMatchReviewDialog(
    entries: List<ReviewEntry>,
    onConfirm: (entry: ReviewEntry, youtubeId: String, title: String, artist: String) -> Unit,
    onSkip: (ReviewEntry) -> Unit,
    onDismiss: () -> Unit,
) {
    var changing by remember { mutableStateOf<ReviewEntry?>(null) }

    changing?.let { entry ->
        YouTubeMatchDialog(
            currentYouTubeId = entry.candidateYoutubeId,
            onConfirm = { result ->
                onConfirm(entry, result.videoId, result.title, result.artist)
                changing = null
            },
            onDismiss = { changing = null },
        )
    }

    ListDialog(onDismiss = onDismiss) {
        item {
            Text(
                text = stringResource(R.string.spotify_library_sync_review_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
            )
        }
        if (entries.isEmpty()) {
            item {
                Text(
                    text = stringResource(R.string.spotify_library_sync_review_empty),
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                )
            }
        }
        items(entries, key = { it.spotifyId }) { entry ->
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp)) {
                Text(
                    text = "${entry.title} — ${entry.artist}",
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (entry.candidateYoutubeId != null) {
                        stringResource(
                            R.string.spotify_library_sync_review_candidate,
                            entry.candidateTitle.orEmpty(),
                            entry.candidateArtist.orEmpty(),
                        )
                    } else {
                        stringResource(R.string.spotify_library_sync_review_no_candidate)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                    TextButton(onClick = { onSkip(entry) }) {
                        Text(stringResource(R.string.spotify_library_sync_review_skip))
                    }
                    TextButton(onClick = { changing = entry }) {
                        Text(stringResource(R.string.spotify_library_sync_review_change))
                    }
                    val candidateId = entry.candidateYoutubeId
                    if (candidateId != null) {
                        TextButton(
                            onClick = {
                                onConfirm(entry, candidateId, entry.candidateTitle.orEmpty(), entry.candidateArtist.orEmpty())
                            },
                        ) {
                            Text(stringResource(R.string.spotify_library_sync_review_confirm))
                        }
                    }
                }
            }
        }
    }
}
