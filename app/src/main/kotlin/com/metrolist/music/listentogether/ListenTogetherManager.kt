/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.listentogether

import android.content.Context
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.WatchEndpoint
import com.metrolist.music.R
import com.metrolist.music.constants.ListenTogetherSyncVolumeKey
import com.metrolist.music.extensions.currentMetadata
import com.metrolist.music.extensions.metadata
import com.metrolist.music.extensions.toMediaItem
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.models.MediaMetadata.Album
import com.metrolist.music.models.MediaMetadata.Artist
import com.metrolist.music.models.toMediaMetadata
import com.metrolist.music.playback.PlayerConnection
import com.metrolist.music.playback.queues.YouTubeQueue
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.getArtistSeparator
import com.metrolist.music.utils.joinToArtistString
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

internal fun canonicalPlaybackQueue(
    currentTrack: TrackInfo,
    upcomingQueue: List<TrackInfo>,
): List<TrackInfo> =
    buildList {
        add(currentTrack)
        upcomingQueue
            .asSequence()
            .filter { it.id != currentTrack.id }
            .distinctBy { it.id }
            .forEach(::add)
    }

internal fun <T> upcomingQueueItems(
    queue: List<T>,
    currentIndex: Int,
): List<T> = if (currentIndex in queue.indices) queue.drop(currentIndex + 1) else emptyList()

/**
 * Manager that bridges the Listen Together WebSocket client with the music player.
 * Handles syncing playback actions between connected users.
 *
 * The player binding is owned by [com.metrolist.music.playback.MusicService], so sync keeps
 * running while the app is in the background or the screen is off.
 */
@Singleton
class ListenTogetherManager
    @Inject
    constructor(
        private val client: ListenTogetherClient,
        @ApplicationContext private val context: Context,
    ) {
        companion object {
            private const val TAG = "ListenTogetherManager"

            private const val DRIFT_CHECK_INTERVAL_MS = 250L

            // Smallest gap between a rebuffer-triggered anchor and the previous one
            private const val MIN_REBUFFER_ANCHOR_GAP_MS = 1_000L

            // How long a host handing over waits for HOST_CHANGED before leaving anyway
            private const val HAND_OVER_TIMEOUT_MS = 5_000L
        }

        private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

        init {
            observePreferences()
        }

        private var playerConnection: PlayerConnection? = null
        private var eventCollectorJob: Job? = null
        private var queueObserverJob: Job? = null
        private var volumeObserverJob: Job? = null
        private var anchorRefreshJob: Job? = null
        private var playerSwapJob: Job? = null

        // The player instance playerListener is registered on; MusicService can swap players.
        private var listenedPlayer: Player? = null

        private val syncHostVolumeEnabled = MutableStateFlow(true)
        private var lastSyncedVolume: Float? = null

        // Guests use the play button as a mute toggle, so their mute state is restored when they leave.
        private var previousMuteState: Boolean? = null

        // The role this manager last acted on. The client's role flow is updated before its event
        // is delivered, so role transitions are decided against this instead.
        private var managedRole: RoomRole = RoomRole.NONE

        // Whether we're currently syncing (to prevent feedback loops)
        @Volatile
        private var isSyncing = false

        // Track the last state we synced to avoid duplicate events
        private var lastSyncedIsPlaying: Boolean? = null
        private var lastSyncedTrackId: String? = null

        // Track last sync action time for debouncing (prevents excessive seeking/pausing)
        private var lastSyncActionTime: Long = 0L

        // elapsedRealtime of the host's last PLAY/PAUSE/SEEK, for the anchor refresh
        private var lastAnchorSentAt: Long = 0L
        private var lastHostPlaybackState: Int = Player.STATE_IDLE

        private val bufferBarrier = BufferBarrier()
        private val sentQueue = SentQueueTracker()

        // Track active sync job to cancel it if a better update arrives
        private var activeSyncJob: Job? = null
        private var driftCorrectionJob: Job? = null
        private var driftBasePlaybackParameters: PlaybackParameters? = null
        private var driftAppliedPlaybackParameters: PlaybackParameters? = null
        private var driftCorrectedPlayer: Player? = null
        private var driftCorrectionGeneration = 0
        private var lastAppliedRevision = 0L
        private var queueSyncGeneration = 0
        private var queueMutationJob: Job? = null
        private var applyNextHostSnapshot = false

        // Generation ID for track changes - incremented on each new track change
        // Used to prevent old coroutines from overwriting newer track loads
        private var currentTrackGeneration: Int = 0

        private val _pendingInviteCode = MutableStateFlow<String?>(null)

        /** Room code from an opened invite link, waiting for the user to confirm the join. */
        val pendingInviteCode: StateFlow<String?> = _pendingInviteCode.asStateFlow()

        // Expose client state
        val connectionState = client.connectionState
        val availability = client.availability
        val roomState = client.roomState
        val role = client.role
        val userId = client.userId
        val pendingJoinRequests = client.pendingJoinRequests
        val bufferingUsers = client.bufferingUsers
        val logs = client.logs
        val events = client.events
        val blockedUsernames = client.blockedUsernames
        val pendingSuggestions = client.pendingSuggestions
        val roomRequest = client.roomRequest
        val networkAvailable = client.networkAvailable
        val ownSuggestions = client.ownSuggestions

        // Set while the host waits for the server to confirm a hand-over before leaving
        private var leaveAfterHandOverJob: Job? = null

        val isInRoom: Boolean get() = client.isInRoom
        val isHost: Boolean get() = client.isHost
        val hasPersistedSession: Boolean get() = client.hasPersistedSession

        private val playerListener =
            object : Player.Listener {
                override fun onPlayWhenReadyChanged(
                    playWhenReady: Boolean,
                    reason: Int,
                ) {
                    try {
                        if (isSyncing || !isHost || !isInRoom) return

                        val connection = playerConnection ?: return
                        if (connection.allowInternalSync) return
                        val player = connection.player

                        Timber.tag(TAG).d("Play state changed: $playWhenReady (reason: $reason)")

                        // ALWAYS ensure track is synced before play/pause
                        val currentTrackId = player.currentMediaItem?.mediaId
                        if (currentTrackId != null && currentTrackId != lastSyncedTrackId) {
                            Timber
                                .tag(TAG)
                                .d("[SYNC] Sending track change before play state: track = $currentTrackId")
                            player.currentMetadata?.let { metadata ->
                                sendTrackChangeInternal(metadata)
                                lastSyncedTrackId = currentTrackId
                                // Reset play state since server resets IsPlaying on track change
                                lastSyncedIsPlaying = false
                            }
                            if (playWhenReady) {
                                Timber.tag(TAG).d("[SYNC] Host is playing, sending PLAY after track change")
                                lastSyncedIsPlaying = true
                                sendAnchor(PlaybackActions.PLAY, currentTrackId, player.currentPosition)
                            }
                            return
                        }

                        // Only send play/pause if track is already synced
                        sendPlayState(playWhenReady, player)
                    } catch (e: Exception) {
                        Timber.tag(TAG).e(e, "Error in onPlayWhenReadyChanged")
                    }
                }

                private fun sendPlayState(
                    playWhenReady: Boolean,
                    player: Player,
                ) {
                    try {
                        val position = player.currentPosition
                        val currentTrackId = player.currentMediaItem?.mediaId

                        if (playWhenReady) {
                            Timber.tag(TAG).d("Host sending PLAY at position $position (track: $currentTrackId)")
                            sendAnchor(PlaybackActions.PLAY, currentTrackId, position)
                            lastSyncedIsPlaying = true
                        } else if (lastSyncedIsPlaying == true) {
                            Timber.tag(TAG).d("Host sending PAUSE at position $position (track: $currentTrackId)")
                            sendAnchor(PlaybackActions.PAUSE, currentTrackId, position)
                            lastSyncedIsPlaying = false
                        }
                    } catch (e: Exception) {
                        Timber.tag(TAG).e(e, "Error in sendPlayState")
                    }
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    val previousState = lastHostPlaybackState
                    lastHostPlaybackState = playbackState
                    try {
                        if (isSyncing || !isHost || !isInRoom) return
                        val connection = playerConnection ?: return
                        if (connection.allowInternalSync) return
                        val player = connection.player
                        // A rebuffer stalls the host while guests keep running; re-anchor once it resumes.
                        val resumedFromRebuffer = previousState == Player.STATE_BUFFERING && playbackState == Player.STATE_READY
                        if (resumedFromRebuffer &&
                            player.playWhenReady &&
                            SystemClock.elapsedRealtime() - lastAnchorSentAt >= MIN_REBUFFER_ANCHOR_GAP_MS &&
                            player.currentMediaItem?.mediaId == lastSyncedTrackId
                        ) {
                            sendAnchor(PlaybackActions.PLAY, lastSyncedTrackId, player.currentPosition)
                        }
                    } catch (e: Exception) {
                        Timber.tag(TAG).e(e, "Error in onPlaybackStateChanged")
                    }
                }

                override fun onMediaItemTransition(
                    mediaItem: MediaItem?,
                    reason: Int,
                ) {
                    try {
                        if (isSyncing || !isHost || !isInRoom) return
                        if (mediaItem == null) return

                        val connection = playerConnection ?: return
                        if (connection.allowInternalSync) return
                        val player = connection.player

                        val trackId = mediaItem.mediaId
                        if (trackId == lastSyncedTrackId) return

                        player.currentMetadata?.let { metadata ->
                            lastSyncedTrackId = trackId
                            // Reset play state tracking since server resets IsPlaying on track change
                            lastSyncedIsPlaying = false

                            Timber.tag(TAG).d("Host sending track change: ${metadata.title}")
                            sendTrackChangeInternal(metadata)

                            if (player.playWhenReady) {
                                Timber.tag(TAG).d("Host is playing during track change, sending PLAY")
                                lastSyncedIsPlaying = true
                                sendAnchor(PlaybackActions.PLAY, trackId, player.currentPosition)
                            }
                        } ?: Timber
                            .tag(TAG)
                            .w("onMediaItemTransition: metadata not ready for $trackId; lastSyncedTrackId unchanged")
                    } catch (e: Exception) {
                        Timber.tag(TAG).e(e, "Error in onMediaItemTransition")
                    }
                }

                override fun onPositionDiscontinuity(
                    oldPosition: Player.PositionInfo,
                    newPosition: Player.PositionInfo,
                    reason: Int,
                ) {
                    try {
                        if (isSyncing || !isHost || !isInRoom) return
                        if (playerConnection?.allowInternalSync == true) return

                        if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                            val trackId = playerConnection?.player?.currentMediaItem?.mediaId
                            Timber.tag(TAG).d("Host sending SEEK to ${newPosition.positionMs} (track: $trackId)")
                            sendAnchor(PlaybackActions.SEEK, trackId, newPosition.positionMs)
                        }
                    } catch (e: Exception) {
                        Timber.tag(TAG).e(e, "Error in onPositionDiscontinuity")
                    }
                }
            }

        /** Host position updates; also restarts the anchor-refresh countdown. */
        private fun sendAnchor(
            action: String,
            trackId: String?,
            position: Long,
        ) {
            client.sendPlaybackAction(action, trackId = trackId, position = position)
            lastAnchorSentAt = SystemClock.elapsedRealtime()
        }

        /**
         * Bind the manager to the service's player. Called by MusicService when its player is
         * ready and with null when the service is destroyed; activities never detach it.
         */
        fun setPlayerConnection(connection: PlayerConnection?) {
            Timber.tag(TAG).d("setPlayerConnection: ${connection != null}, isInRoom: $isInRoom")
            val oldConnection = playerConnection
            if (oldConnection === connection) return

            try {
                detachPlayerListener()
                stopHostServices()
                playerSwapJob?.cancel()
                playerSwapJob = null
                oldConnection?.shouldBlockPlaybackChanges = null
                oldConnection?.onRestartSong = null
                cancelDriftCorrection()
                invalidatePendingQueueMutations()

                playerConnection = connection
                if (connection == null) return

                connection.shouldBlockPlaybackChanges = { isInRoom && !isHost }
                connection.onRestartSong = {
                    try {
                        if (isHost && !isSyncing) {
                            val trackId = connection.player.currentMediaItem?.mediaId
                            // 1 ms instead of 0: a zero position is indistinguishable from "unset" on the wire.
                            sendAnchor(PlaybackActions.SEEK, trackId, 1L)
                        }
                    } catch (e: Exception) {
                        Timber.tag(TAG).e(e, "Error in onRestartSong")
                    }
                }
                playerSwapJob =
                    scope.launch {
                        connection.service.playerFlow.collect { player ->
                            if (player != null && listenedPlayer != null && listenedPlayer !== player) {
                                Timber.tag(TAG).d("Service swapped its player, moving the sync listener")
                                attachPlayerListener()
                            }
                        }
                    }

                if (isInRoom) {
                    if (adoptClientRoleIfMissed()) return
                    if (managedRole == RoomRole.HOST) {
                        attachPlayerListener()
                        startHostServices()
                        // Becoming host before a player existed broadcast nothing; announce it now.
                        if (oldConnection == null) {
                            val localTrackId = currentPlayerOrNull()?.currentMediaItem?.mediaId
                            broadcastHostState(includeTrack = roomState.value?.currentTrackOrNull?.id != localTrackId)
                        }
                    }
                    if (!isHost || oldConnection != null) {
                        applyNextHostSnapshot = isHost
                        client.requestSync()
                    }
                }
            } catch (e: Exception) {
                Timber.tag(TAG).e(e, "Error in setPlayerConnection")
            }
        }

        /**
         * A saved session can be resumed while the app starts, before this manager collects
         * events or has a player, so the Reconnected/JoinApproved event may never reach it. Adopt
         * the client's role here and catch up. Returns true when it did.
         */
        private fun adoptClientRoleIfMissed(): Boolean {
            if (!isInRoom || playerConnection == null) return false
            val clientRole = if (isHost) RoomRole.HOST else RoomRole.GUEST
            if (managedRole == clientRole) return false
            Timber.tag(TAG).d("Adopting missed $clientRole role for room ${roomState.value?.roomCode}")
            if (clientRole == RoomRole.HOST) {
                if (managedRole != RoomRole.HOST) restoreGuestMuteState()
                applyRole(RoomRole.HOST)
                val localTrackId = currentPlayerOrNull()?.currentMediaItem?.mediaId
                broadcastHostState(includeTrack = roomState.value?.currentTrackOrNull?.id != localTrackId)
            } else {
                saveMuteStateOnJoin()
                applyRole(RoomRole.GUEST)
                applyNextHostSnapshot = false
                client.requestSync()
            }
            return true
        }

        private fun currentPlayerOrNull(): Player? =
            playerConnection?.let { connection ->
                connection.service.playerFlow.value ?: runCatching { connection.player }.getOrNull()
            }

        private fun attachPlayerListener() {
            val player = currentPlayerOrNull() ?: return
            if (listenedPlayer === player) return
            listenedPlayer?.removeListener(playerListener)
            player.addListener(playerListener)
            listenedPlayer = player
            lastHostPlaybackState = player.playbackState
        }

        private fun detachPlayerListener() {
            listenedPlayer?.removeListener(playerListener)
            listenedPlayer = null
        }

        private fun observePreferences() {
            scope.launch {
                context.dataStore.data
                    .map { it[ListenTogetherSyncVolumeKey] ?: true }
                    .distinctUntilChanged()
                    .collect { enabled ->
                        syncHostVolumeEnabled.value = enabled
                    }
            }
        }

        /**
         * Initialize event collection. Safe to call more than once.
         */
        fun initialize() {
            if (eventCollectorJob?.isActive == true) return
            Timber.tag(TAG).d("Initializing ListenTogetherManager")
            eventCollectorJob =
                scope.launch {
                    // Events emitted before this collector started are gone (no replay).
                    adoptClientRoleIfMissed()
                    client.events.collect { event ->
                        try {
                            Timber.tag(TAG).d("Received event: $event")
                            handleEvent(event)
                        } catch (e: Exception) {
                            Timber.tag(TAG).e(e, "Error handling event: $event")
                        }
                    }
                }
        }

        /** Starts or stops the host-only services for [newRole]. */
        private fun applyRole(newRole: RoomRole) {
            managedRole = newRole
            if (newRole == RoomRole.HOST) {
                cancelDriftCorrection()
                bufferBarrier.clear()
                attachPlayerListener()
                startHostServices()
            } else {
                detachPlayerListener()
                stopHostServices()
            }
        }

        private fun startHostServices() {
            val connection = playerConnection ?: return
            startQueueSyncObservation(connection)
            startVolumeSyncObservation(connection)
            startAnchorRefresh()
        }

        private fun stopHostServices() {
            stopQueueSyncObservation()
            stopVolumeSyncObservation()
            stopAnchorRefresh()
        }

        /**
         * Sends the host's current track (when guests may not have it) and position, e.g. after
         * creating a room or becoming host.
         */
        private fun broadcastHostState(includeTrack: Boolean) {
            val player = currentPlayerOrNull() ?: return
            val metadata = player.currentMetadata ?: return
            lastSyncedTrackId = metadata.id
            lastSyncedIsPlaying = false
            if (includeTrack) sendTrackChangeInternal(metadata)
            if (player.playWhenReady) {
                lastSyncedIsPlaying = true
                sendAnchor(PlaybackActions.PLAY, metadata.id, player.currentPosition)
            } else if (!includeTrack) {
                sendAnchor(PlaybackActions.PAUSE, metadata.id, player.currentPosition)
            }
        }

        private fun handleEvent(event: ListenTogetherEvent) {
            when (event) {
                is ListenTogetherEvent.RoomCreated -> {
                    Timber.tag(TAG).d("Room created: ${event.roomCode}")
                    applyRole(RoomRole.HOST)
                    lastSyncedIsPlaying = null
                    lastSyncedTrackId = null
                    broadcastHostState(includeTrack = true)
                }

                is ListenTogetherEvent.JoinApproved -> {
                    Timber.tag(TAG).d("Join approved for room: ${event.roomCode}")
                    saveMuteStateOnJoin()
                    applyRole(RoomRole.GUEST)
                    lastAppliedRevision = event.state.revision
                    applyPlaybackState(
                        currentTrack = event.state.currentTrackOrNull,
                        isPlaying = event.state.isPlaying,
                        position = event.state.position,
                        queue = event.state.queue,
                        effectiveAtServerTime = event.state.lastUpdate,
                    )
                    applyHostVolumeIfNeeded(event.state.volume)
                }

                is ListenTogetherEvent.PlaybackSync -> {
                    // Guests handle all sync actions; the host only applies queue ops.
                    val actionType = event.action.action
                    val isQueueOp =
                        actionType == PlaybackActions.QUEUE_ADD ||
                            actionType == PlaybackActions.QUEUE_REMOVE ||
                            actionType == PlaybackActions.QUEUE_CLEAR
                    if (!isHost || isQueueOp) {
                        handlePlaybackSync(event.action)
                    }
                }

                is ListenTogetherEvent.BufferComplete -> {
                    if (managedRole != RoomRole.HOST && bufferBarrier.markComplete(event.trackId)) {
                        applyPendingSyncIfReady()
                    }
                }

                is ListenTogetherEvent.SyncStateReceived -> {
                    if (!isHost || applyNextHostSnapshot) {
                        val forceFullState = applyNextHostSnapshot
                        applyNextHostSnapshot = false
                        handleSyncState(event.state, forceFullState)
                    }
                }

                is ListenTogetherEvent.Kicked -> {
                    Timber.tag(TAG).d("Kicked from room: ${event.reason}")
                    cleanup(endsGuestSession = true)
                }

                is ListenTogetherEvent.Reconnected -> {
                    Timber.tag(TAG).d("Reconnected to room: ${event.roomCode}, isHost: ${event.isHost}")
                    try {
                        if (event.isHost) {
                            if (managedRole != RoomRole.HOST) restoreGuestMuteState()
                            applyRole(RoomRole.HOST)
                            val localTrackId = currentPlayerOrNull()?.currentMediaItem?.mediaId
                            broadcastHostState(includeTrack = event.state.currentTrackOrNull?.id != localTrackId)
                        } else {
                            saveMuteStateOnJoin()
                            applyRole(RoomRole.GUEST)
                            lastAppliedRevision = event.state.revision
                            applyPlaybackState(
                                currentTrack = event.state.currentTrackOrNull,
                                isPlaying = event.state.isPlaying,
                                position = event.state.position,
                                queue = event.state.queue,
                                effectiveAtServerTime = event.state.lastUpdate,
                                bypassBuffer = true,
                            )
                            applyHostVolumeIfNeeded(event.state.volume)
                        }
                    } catch (e: Exception) {
                        Timber.tag(TAG).e(e, "Error handling Reconnected event")
                    }
                }

                is ListenTogetherEvent.HostChanged -> {
                    Timber.tag(TAG).d("Host changed: new host is ${event.newHostName} (${event.newHostId})")
                    if (leaveAfterHandOverJob?.isActive == true && event.newHostId != userId.value) {
                        leaveRoom()
                        return
                    }
                    when (hostTransition(managedRole, event.newHostId, userId.value)) {
                        HostTransition.GAINED -> {
                            Timber.tag(TAG).d("Local user gained host role")
                            restoreGuestMuteState()
                            applyRole(RoomRole.HOST)
                            val localTrackId = currentPlayerOrNull()?.currentMediaItem?.mediaId
                            broadcastHostState(includeTrack = roomState.value?.currentTrackOrNull?.id != localTrackId)
                        }

                        HostTransition.LOST -> {
                            Timber.tag(TAG).d("Local user lost host role")
                            saveMuteStateOnJoin()
                            applyRole(RoomRole.GUEST)
                            lastSyncedIsPlaying = null
                            lastSyncedTrackId = null
                        }

                        HostTransition.UNCHANGED -> Unit
                    }
                }

                is ListenTogetherEvent.ConnectionError -> {
                    Timber.tag(TAG).e("Connection error: ${event.error}")
                    // The room is only over when the client gave up its session too.
                    cleanup(endsGuestSession = !client.isInRoom)
                }

                is ListenTogetherEvent.ServerError -> {
                    // session_not_found / room_not_found end the room without a Kicked event.
                    if (!client.isInRoom && managedRole != RoomRole.NONE) cleanup(endsGuestSession = true)
                }

                else -> { /* Other events handled by UI */ }
            }
        }

        /**
         * Stops all room syncing. [endsGuestSession] marks a guest's final exit (leave, kick, room
         * closed): the guest's playback is paused then, because the music belonged to the host.
         */
        private fun cleanup(endsGuestSession: Boolean = false) {
            val pauseGuestPlayback = endsGuestSession && managedRole == RoomRole.GUEST
            if (managedRole == RoomRole.GUEST || previousMuteState != null) {
                restoreGuestMuteState()
            }
            if (pauseGuestPlayback) playerConnection?.player?.pause()
            managedRole = RoomRole.NONE
            detachPlayerListener()
            stopHostServices()
            cancelDriftCorrection()
            activeSyncJob?.cancel()
            lastSyncedIsPlaying = null
            lastSyncedTrackId = null
            bufferBarrier.clear()
            isSyncing = false
            lastSyncActionTime = 0L
            lastAnchorSentAt = 0L
            lastAppliedRevision = 0L
            applyNextHostSnapshot = false
            invalidatePendingQueueMutations()
            ++currentTrackGeneration // Invalidate any pending track-change coroutines
        }

        /** Remembers the mute state from before the user became a guest, so leaving can restore it. */
        private fun saveMuteStateOnJoin() {
            val connection = playerConnection ?: return
            if (previousMuteState == null) {
                previousMuteState = connection.isMuted.value
                Timber.tag(TAG).d("Saved mute state on join: $previousMuteState")
            }
        }

        /** Undoes a guest's mute when they stop being a guest (leave, kick, or becoming host). */
        private fun restoreGuestMuteState() {
            val connection = playerConnection ?: return
            val savedState = previousMuteState ?: false
            if (connection.isMuted.value != savedState) {
                Timber.tag(TAG).d("Restoring mute state: muted=$savedState")
                connection.setMuted(savedState)
            }
            previousMuteState = null
        }

        private fun applyHostVolumeIfNeeded(volume: Float?) {
            if (!syncHostVolumeEnabled.value || isHost || !isInRoom) return
            val connection = playerConnection ?: return
            val target = volume?.coerceIn(0f, 1f) ?: return
            connection.service.playerVolume.value = target
        }

        private fun cancelDriftCorrection() {
            driftCorrectionGeneration++
            driftCorrectionJob?.cancel()
            driftCorrectionJob = null
            restoreDriftCorrectionSpeed()
        }

        private fun restoreDriftCorrectionSpeed() {
            val player = driftCorrectedPlayer
            val parameters = driftBasePlaybackParameters
            val appliedParameters = driftAppliedPlaybackParameters
            if (player != null && parameters != null && appliedParameters != null && player.playbackParameters == appliedParameters) {
                player.setPlaybackParameters(parameters)
            }
            driftBasePlaybackParameters = null
            driftAppliedPlaybackParameters = null
            driftCorrectedPlayer = null
        }

        private fun invalidatePendingQueueMutations() {
            queueSyncGeneration++
            queueMutationJob?.cancel()
            queueMutationJob = null
        }

        private fun enqueueQueueMutation(
            generation: Int,
            mutation: suspend () -> Unit,
        ) {
            val previous = queueMutationJob
            queueMutationJob =
                scope.launch {
                    previous?.join()
                    if (generation != queueSyncGeneration) return@launch
                    mutation()
                }
        }

        private fun applyCanonicalUpcomingQueue(
            connection: PlayerConnection,
            queue: List<TrackInfo>,
            queueTitle: String?,
        ) {
            invalidatePendingQueueMutations()
            if (playerConnection !== connection) return

            val player = connection.player
            val state = roomState.value
            val currentTrack = state?.currentTrackOrNull
            if (currentTrack != null && player.currentMediaItem?.mediaId != currentTrack.id) {
                applyPlaybackState(
                    currentTrack = currentTrack,
                    isPlaying = state.isPlaying,
                    position = state.position,
                    queue = queue,
                    queueTitle = queueTitle,
                    effectiveAtServerTime = state.lastUpdate,
                    bypassBuffer = true,
                )
                return
            }

            val currentIndex = player.currentMediaItemIndex
            if (currentIndex < 0) return
            val mediaItems =
                currentTrack
                    ?.let { canonicalPlaybackQueue(it, queue).drop(1) }
                    .orEmpty()
                    .asSequence()
                    .map { it.toMediaMetadata().toMediaItem() }
                    .toList()

            connection.allowInternalSync = true
            try {
                player.shuffleModeEnabled = false
                if (player.mediaItemCount > currentIndex + 1) {
                    player.removeMediaItems(currentIndex + 1, player.mediaItemCount)
                }
                if (mediaItems.isNotEmpty()) {
                    player.addMediaItems(currentIndex + 1, mediaItems)
                }
                if (queueTitle != null) {
                    connection.service.queueTitle = queueTitle
                }
            } finally {
                connection.allowInternalSync = false
            }
        }

        /**
         * Keeps a guest on the host's timeline after an anchor: nudges playback speed for small
         * drift and seeks once the drift reaches the hard threshold. The drift is judged only once
         * the player is ready and the clock is synced. [catchUp] marks the start of playback from a
         * room state (join, reconnect, full sync), where loading leaves the guest behind and a hard
         * seek is re-checked because the seek itself rebuffers.
         */
        private fun startDriftCorrection(
            connection: PlayerConnection,
            trackId: String?,
            position: Long,
            effectiveAtServerTime: Long?,
            catchUp: Boolean = false,
        ) {
            cancelDriftCorrection()
            val player = connection.player
            if (!player.playWhenReady || effectiveAtServerTime == null || effectiveAtServerTime <= 0L) return

            val baseParameters = player.playbackParameters
            driftBasePlaybackParameters = baseParameters
            driftCorrectedPlayer = player
            val generation = driftCorrectionGeneration
            val maxHardSeeks = if (catchUp) MAX_CATCH_UP_HARD_SEEKS else 1
            driftCorrectionJob =
                scope.launch {
                    val clockWaitDeadline = SystemClock.elapsedRealtime() + CLOCK_SYNC_WAIT_MS
                    var hardSeeks = 0
                    while (
                        generation == driftCorrectionGeneration &&
                        playerConnection === connection &&
                        managedRole != RoomRole.HOST &&
                        player.playWhenReady &&
                        (trackId == null || player.currentMediaItem?.mediaId == trackId)
                    ) {
                        val serverNow = client.serverTimeNow()
                        val correction =
                            catchUpCorrection(
                                anchorPosition = position,
                                anchorServerTime = effectiveAtServerTime,
                                serverNow = serverNow,
                                localPosition = player.currentPosition,
                                playerReady = player.playbackState == Player.STATE_READY,
                            )
                        if (correction == null) {
                            if (serverNow == null && SystemClock.elapsedRealtime() > clockWaitDeadline) break
                            delay(DRIFT_CHECK_INTERVAL_MS)
                            continue
                        }
                        when (correction) {
                            DriftCorrection.None -> break

                            DriftCorrection.Hard -> {
                                val target = anchorTargetPosition(position, effectiveAtServerTime, serverNow) ?: break
                                Timber.tag(TAG).d("Guest: hard sync ${player.currentPosition} -> $target")
                                connection.seekTo(target)
                                if (++hardSeeks >= maxHardSeeks) break
                                delay(DRIFT_CHECK_INTERVAL_MS)
                            }

                            is DriftCorrection.Soft -> {
                                val appliedParameters = driftAppliedPlaybackParameters
                                // Someone else changed the speed meanwhile; do not fight them.
                                if (appliedParameters != null && player.playbackParameters != appliedParameters) break
                                val correctedParameters = baseParameters.withSpeed(baseParameters.speed * correction.speedMultiplier)
                                if (correctedParameters != appliedParameters) {
                                    player.setPlaybackParameters(correctedParameters)
                                    driftAppliedPlaybackParameters = correctedParameters
                                }
                                delay(DRIFT_CHECK_INTERVAL_MS)
                            }
                        }
                    }

                    if (generation == driftCorrectionGeneration) {
                        restoreDriftCorrectionSpeed()
                        driftCorrectionJob = null
                    }
                }
        }

        private fun applyPendingSyncIfReady() {
            val connection = playerConnection ?: return
            val barrierTrackId = bufferBarrier.trackId
            val pending = bufferBarrier.releaseIfReady() ?: return
            val pendingTrackId = pending.currentTrackOrNull?.id ?: barrierTrackId
            val player = connection.player

            Timber.tag(TAG).d("Applying pending sync: track=$pendingTrackId, pos=${pending.position}, play=${pending.isPlaying}")
            isSyncing = true

            val anchorTime = pending.lastUpdate.takeIf { it > 0L }
            val targetPos = client.positionAtServerTime(pending.position, anchorTime, pending.isPlaying)
            val posDiff = abs(player.currentPosition - targetPos)
            val willPlay = pending.isPlaying

            if (posDiff > SOFT_SYNC_THRESHOLD_MS) {
                Timber.tag(TAG).d("Applying pending sync: seeking ${player.currentPosition} -> $targetPos (diff ${posDiff}ms)")
                connection.seekTo(targetPos)
            }

            if (willPlay && !player.playWhenReady) {
                connection.play()
            } else if (!willPlay && player.playWhenReady) {
                connection.pause()
            }
            if (willPlay) {
                startDriftCorrection(connection, pendingTrackId, pending.position, anchorTime, catchUp = true)
            } else {
                cancelDriftCorrection()
            }

            scope.launch {
                delay(200)
                isSyncing = false
            }
        }

        /**
         * True when the host attached a [PlaybackActionPayload.trackId] and the local player
         * is not on that item (or has no item). Prevents PLAY/PAUSE/SEEK from adjusting the wrong song.
         */
        private fun guestNeedsTrackReconcile(
            actionTrackId: String?,
            localMediaId: String?,
        ): Boolean {
            val expected = actionTrackId?.takeIf { it.isNotEmpty() } ?: return false
            return localMediaId == null || localMediaId != expected
        }

        /**
         * Reload guest playback from [roomState] when it matches [expectedTrackId], else ask the server.
         */
        private fun reconcileGuestToHostTrack(
            expectedTrackId: String,
            wantPlaying: Boolean,
            positionMs: Long,
        ) {
            val snapshot = roomState.value
            val serverTrack = snapshot?.currentTrackOrNull
            val queue = snapshot?.queue?.takeIf { it.isNotEmpty() }
            if (serverTrack?.id == expectedTrackId) {
                Timber
                    .tag(TAG)
                    .w("Guest: wrong local track — reloading ${serverTrack.title} from room state")
                applyPlaybackState(
                    currentTrack = serverTrack,
                    isPlaying = wantPlaying,
                    position = positionMs,
                    queue = queue,
                    bypassBuffer = true,
                )
            } else {
                Timber
                    .tag(TAG)
                    .w(
                        "Guest: track mismatch (PLAY/PAUSE expected id=$expectedTrackId, room has ${serverTrack?.id}) — requestSync",
                    )
                client.requestSync()
            }
        }

        /** Merges a host play/pause/seek into the state held back by the buffer barrier. */
        private fun holdBackForBarrier(
            action: PlaybackActionPayload,
            isPlaying: Boolean,
            position: Long,
        ) {
            val serverTime = action.serverTimeOrNull ?: 0L
            bufferBarrier.updatePending { pending ->
                (
                    pending ?: SyncStatePayload(
                        currentTrack = roomState.value?.currentTrackOrNull,
                        isPlaying = isPlaying,
                        position = position,
                        lastUpdate = serverTime,
                        revision = action.revision,
                    )
                ).copy(
                    isPlaying = isPlaying,
                    position = position,
                    lastUpdate = serverTime,
                    revision = action.revision,
                )
            }
        }

        private fun handlePlaybackSync(action: PlaybackActionPayload) {
            if (action.revision > 0L && action.revision < lastAppliedRevision) {
                Timber.tag(TAG).d("Ignoring stale playback revision ${action.revision} < $lastAppliedRevision")
                return
            }
            lastAppliedRevision = maxOf(lastAppliedRevision, action.revision)
            val connection = playerConnection
            if (connection == null) {
                Timber.tag(TAG).w("Cannot sync playback - no player connection")
                return
            }
            val player = connection.player
            val actionPosition = action.positionOrNull
            val actionTrackId = action.trackIdOrNull
            val actionTrackInfo = action.trackInfoOrNull
            val actionServerTime = action.serverTimeOrNull
            val actionQueueTitle = action.queueTitleOrNull

            Timber.tag(TAG).d("Handling playback sync: ${action.action}, position: $actionPosition")

            isSyncing = true

            try {
                when (action.action) {
                    PlaybackActions.PLAY -> {
                        val basePos = actionPosition ?: 0L
                        val now = SystemClock.elapsedRealtime()
                        val adjustedPos = client.positionAtServerTime(basePos, actionServerTime, isPlaying = true)

                        val playTarget = actionTrackId
                        if (bufferBarrier.isActive && playTarget != null && playTarget != bufferBarrier.trackId) {
                            Timber
                                .tag(TAG)
                                .w("Guest: PLAY targets $playTarget but was buffering ${bufferBarrier.trackId} — switching")
                            bufferBarrier.clear()
                            reconcileGuestToHostTrack(playTarget, wantPlaying = true, positionMs = adjustedPos)
                            lastSyncActionTime = now
                            return
                        }

                        if (bufferBarrier.isActive) {
                            holdBackForBarrier(action, isPlaying = true, position = basePos)
                            applyPendingSyncIfReady()
                            return
                        }

                        if (guestNeedsTrackReconcile(playTarget, player.currentMediaItem?.mediaId)) {
                            reconcileGuestToHostTrack(playTarget!!, wantPlaying = true, positionMs = adjustedPos)
                            lastSyncActionTime = now
                            return
                        }

                        val alreadyPlaying = player.playWhenReady
                        if (!alreadyPlaying) {
                            cancelDriftCorrection()
                            if (abs(player.currentPosition - adjustedPos) > SOFT_SYNC_THRESHOLD_MS) {
                                connection.seekTo(adjustedPos)
                            }
                            connection.play()
                        }
                        if (actionServerTime != null) {
                            // Every anchor gets a soft correction; the loop seeks only beyond the hard threshold.
                            startDriftCorrection(connection, playTarget, basePos, actionServerTime)
                        } else if (alreadyPlaying && abs(player.currentPosition - adjustedPos) >= HARD_SYNC_THRESHOLD_MS) {
                            cancelDriftCorrection()
                            connection.seekTo(adjustedPos)
                        }
                        lastSyncActionTime = now
                    }

                    PlaybackActions.PAUSE -> {
                        val pos = actionPosition ?: 0L
                        val now = SystemClock.elapsedRealtime()
                        cancelDriftCorrection()

                        val pauseTarget = actionTrackId
                        if (bufferBarrier.isActive && pauseTarget != null && pauseTarget != bufferBarrier.trackId) {
                            bufferBarrier.clear()
                            reconcileGuestToHostTrack(pauseTarget, wantPlaying = false, positionMs = pos)
                            lastSyncActionTime = now
                            return
                        }

                        if (bufferBarrier.isActive) {
                            holdBackForBarrier(action, isPlaying = false, position = pos)
                            applyPendingSyncIfReady()
                            return
                        }

                        if (guestNeedsTrackReconcile(pauseTarget, player.currentMediaItem?.mediaId)) {
                            reconcileGuestToHostTrack(pauseTarget!!, wantPlaying = false, positionMs = pos)
                            lastSyncActionTime = now
                            return
                        }

                        if (player.playWhenReady) {
                            connection.pause()
                        }
                        if (abs(player.currentPosition - pos) > SOFT_SYNC_THRESHOLD_MS) {
                            connection.seekTo(pos)
                        }
                        lastSyncActionTime = now
                    }

                    PlaybackActions.SEEK -> {
                        val pos = actionPosition ?: 0L
                        val now = SystemClock.elapsedRealtime()
                        val playing = roomState.value?.isPlaying == true
                        val adjustedPos = client.positionAtServerTime(pos, actionServerTime, playing)

                        val seekTarget = actionTrackId
                        if (bufferBarrier.isActive && (seekTarget == null || seekTarget == bufferBarrier.trackId)) {
                            holdBackForBarrier(action, isPlaying = playing, position = pos)
                            return
                        }
                        if (guestNeedsTrackReconcile(seekTarget, player.currentMediaItem?.mediaId)) {
                            if (seekTarget != null) {
                                reconcileGuestToHostTrack(
                                    seekTarget,
                                    wantPlaying = player.playWhenReady,
                                    positionMs = adjustedPos,
                                )
                            } else {
                                client.requestSync()
                            }
                            lastSyncActionTime = now
                            return
                        }

                        cancelDriftCorrection()
                        if (abs(player.currentPosition - adjustedPos) > SOFT_SYNC_THRESHOLD_MS) {
                            connection.seekTo(adjustedPos)
                        }
                        if (playing) {
                            startDriftCorrection(connection, seekTarget, pos, actionServerTime)
                        }
                        lastSyncActionTime = now
                    }

                    PlaybackActions.CHANGE_TRACK -> {
                        cancelDriftCorrection()
                        actionTrackInfo?.let { track ->
                            Timber.tag(TAG).d("Guest: CHANGE_TRACK to ${track.title}, queue size=${action.queue?.size}")

                            // Reset sync debounce timer on track change - this is a fresh sync cycle
                            lastSyncActionTime = 0L

                            if (action.revision > 0L || !action.queue.isNullOrEmpty()) {
                                applyPlaybackState(
                                    currentTrack = track,
                                    isPlaying = false, // Updated by the following PLAY via the buffer barrier
                                    position = 0,
                                    queue = action.queue.orEmpty(),
                                    queueTitle = actionQueueTitle,
                                )
                            } else {
                                // Legacy servers without a queue: resolve the track over the network
                                syncToTrack(track, false, 0)
                            }
                        }
                    }

                    PlaybackActions.SKIP_NEXT -> {
                        Timber.tag(TAG).d("Guest: SKIP_NEXT")
                        connection.seekToNext()
                    }

                    PlaybackActions.SKIP_PREV -> {
                        Timber.tag(TAG).d("Guest: SKIP_PREV")
                        connection.seekToPrevious()
                    }

                    PlaybackActions.QUEUE_ADD -> {
                        val track = actionTrackInfo
                        if (action.revision > 0L) {
                            applyCanonicalUpcomingQueue(connection, action.queue.orEmpty(), actionQueueTitle)
                        } else if (track == null) {
                            Timber.tag(TAG).w("QUEUE_ADD missing trackInfo")
                        } else {
                            Timber.tag(TAG).d("Guest: QUEUE_ADD ${track.title}, insertNext=${action.insertNext}")
                            val actionQueueGeneration = queueSyncGeneration
                            enqueueQueueMutation(actionQueueGeneration) {
                                val result = withContext(Dispatchers.IO) { YouTube.queue(listOf(track.id)) }
                                if (queueSyncGeneration != actionQueueGeneration || playerConnection !== connection) {
                                    return@enqueueQueueMutation
                                }
                                result
                                    .onSuccess { list ->
                                        val mediaItem =
                                            list
                                                .firstOrNull()
                                                ?.toMediaMetadata()
                                                ?.copy(
                                                    suggestedBy = track.suggestedBy.takeIf(String::isNotEmpty),
                                                )?.toMediaItem()
                                        if (mediaItem != null) {
                                            connection.allowInternalSync = true
                                            try {
                                                if (action.insertNext) {
                                                    connection.playNext(mediaItem)
                                                } else {
                                                    connection.addToQueue(mediaItem)
                                                }
                                            } finally {
                                                connection.allowInternalSync = false
                                            }
                                        } else {
                                            Timber.tag(TAG).w("QUEUE_ADD failed to resolve media item for ${track.id}")
                                        }
                                    }.onFailure {
                                        Timber.tag(TAG).e(it, "QUEUE_ADD metadata fetch failed")
                                    }
                            }
                        }
                    }

                    PlaybackActions.QUEUE_REMOVE -> {
                        val removeId = actionTrackId
                        if (action.revision > 0L) {
                            applyCanonicalUpcomingQueue(connection, action.queue.orEmpty(), actionQueueTitle)
                        } else if (removeId.isNullOrEmpty()) {
                            Timber.tag(TAG).w("QUEUE_REMOVE missing trackId")
                        } else {
                            val actionQueueGeneration = queueSyncGeneration
                            enqueueQueueMutation(actionQueueGeneration) {
                                if (playerConnection !== connection) return@enqueueQueueMutation
                                val startIndex = player.currentMediaItemIndex + 1
                                val removeIndex =
                                    (startIndex until player.mediaItemCount).firstOrNull { player.getMediaItemAt(it).mediaId == removeId }
                                if (removeIndex != null) {
                                    Timber.tag(TAG).d("Guest: QUEUE_REMOVE index=$removeIndex id=$removeId")
                                    player.removeMediaItem(removeIndex)
                                } else {
                                    Timber.tag(TAG).w("QUEUE_REMOVE id not found in queue: $removeId")
                                }
                            }
                        }
                    }

                    PlaybackActions.QUEUE_CLEAR -> {
                        if (action.revision > 0L) {
                            applyCanonicalUpcomingQueue(connection, action.queue.orEmpty(), actionQueueTitle)
                        } else {
                            val actionQueueGeneration = queueSyncGeneration
                            enqueueQueueMutation(actionQueueGeneration) {
                                if (playerConnection !== connection) return@enqueueQueueMutation
                                val currentIndex = player.currentMediaItemIndex
                                val count = player.mediaItemCount
                                if (count > currentIndex + 1) {
                                    Timber.tag(TAG).d("Guest: QUEUE_CLEAR removing ${count - currentIndex - 1} items after current")
                                    player.removeMediaItems(currentIndex + 1, count)
                                }
                            }
                        }
                    }

                    PlaybackActions.SET_VOLUME -> {
                        applyHostVolumeIfNeeded(action.volumeOrNull)
                    }

                    PlaybackActions.SYNC_QUEUE -> {
                        invalidatePendingQueueMutations()
                        val queue = action.queue
                        val queueTitle = actionQueueTitle
                        if (queue != null) {
                            Timber.tag(TAG).d("Guest: SYNC_QUEUE size=${queue.size}")
                            if (action.revision > 0L) {
                                applyCanonicalUpcomingQueue(connection, queue, queueTitle)
                                return
                            }
                            // Cancel any pending "smart" sync (e.g. YouTube radio fetch) in favor of this authoritative queue
                            activeSyncJob?.cancel()

                            if (playerConnection !== connection) return

                            val mediaItems = queue.map { track -> track.toMediaMetadata().toMediaItem() }
                            val currentId = player.currentMediaItem?.mediaId
                            val newIndex = if (currentId != null) mediaItems.indexOfFirst { it.mediaId == currentId } else -1
                            val currentPos = player.currentPosition
                            val wasPlaying = player.isPlaying

                            connection.allowInternalSync = true
                            try {
                                if (newIndex != -1) {
                                    player.setMediaItems(mediaItems, newIndex, currentPos)
                                } else {
                                    val hostCurrentId = roomState.value?.currentTrackOrNull?.id
                                    val hostIdx =
                                        if (hostCurrentId != null) mediaItems.indexOfFirst { it.mediaId == hostCurrentId } else -1
                                    val hostPos = roomState.value?.position?.coerceAtLeast(0L) ?: 0L
                                    if (hostIdx >= 0) {
                                        Timber.tag(TAG).d("SYNC_QUEUE: aligning to host current index=$hostIdx from room state")
                                        player.setMediaItems(mediaItems, hostIdx, hostPos)
                                    } else {
                                        Timber.tag(TAG).w("SYNC_QUEUE: host current track not in queue; defaulting to start")
                                        player.setMediaItems(mediaItems, 0, 0L)
                                    }
                                }
                            } finally {
                                connection.allowInternalSync = false
                            }

                            if (wasPlaying && !player.isPlaying) {
                                connection.play()
                            }

                            try {
                                connection.service.queueTitle = queueTitle
                            } catch (e: Exception) {
                                Timber.tag(TAG).e(e, "Failed to set queue title during SYNC_QUEUE")
                            }
                        }
                    }
                }
            } finally {
                // Minimal delay to prevent feedback loops
                scope.launch {
                    delay(200)
                    isSyncing = false
                }
            }
        }

        private fun handleSyncState(
            state: SyncStatePayload,
            forceFullState: Boolean = false,
        ) {
            if (state.revision > 0L && state.revision < lastAppliedRevision) {
                Timber.tag(TAG).d("Ignoring stale sync revision ${state.revision} < $lastAppliedRevision")
                return
            }
            lastAppliedRevision = maxOf(lastAppliedRevision, state.revision)
            val currentTrack = state.currentTrackOrNull
            Timber.tag(TAG).d("handleSyncState: playing=${state.isPlaying}, pos=${state.position}, track=${currentTrack?.id}")
            if (!forceFullState && currentTrack != null && bufferBarrier.trackId == currentTrack.id) {
                bufferBarrier.updatePending { state }
                applyPendingSyncIfReady()
                applyHostVolumeIfNeeded(state.volume)
                return
            }
            val localTrackId = currentPlayerOrNull()?.currentMediaItem?.mediaId
            if (!forceFullState && currentTrack != null && localTrackId == currentTrack.id && !bufferBarrier.isActive) {
                handlePlaybackSync(
                    PlaybackActionPayload(
                        action = if (state.isPlaying) PlaybackActions.PLAY else PlaybackActions.PAUSE,
                        trackId = currentTrack.id,
                        position = state.position,
                        serverTime = state.lastUpdate,
                        revision = state.revision,
                    ),
                )
                applyHostVolumeIfNeeded(state.volume)
                return
            }
            applyPlaybackState(
                currentTrack = currentTrack,
                isPlaying = state.isPlaying,
                position = state.position,
                queue = state.queue,
                effectiveAtServerTime = state.lastUpdate,
                bypassBuffer = true, // Manual sync: bypass buffer
            )
            applyHostVolumeIfNeeded(state.volume)
        }

        private fun applyPlaybackState(
            currentTrack: TrackInfo?,
            isPlaying: Boolean,
            position: Long,
            queue: List<TrackInfo>?,
            queueTitle: String? = null,
            effectiveAtServerTime: Long? = null,
            bypassBuffer: Boolean = false,
        ) {
            invalidatePendingQueueMutations()
            val connection = playerConnection
            if (connection == null) {
                Timber.tag(TAG).w("Cannot apply playback state - no player")
                return
            }
            val player = connection.player
            cancelDriftCorrection()
            val initialPosition = client.positionAtServerTime(position, effectiveAtServerTime, isPlaying)

            Timber
                .tag(TAG)
                .d("Applying playback state: track=${currentTrack?.id}, pos=$position, queue=${queue?.size}, bypassBuffer=$bypassBuffer")

            activeSyncJob?.cancel()

            if (currentTrack == null) {
                Timber.tag(TAG).d("No track in state, pausing")
                bufferBarrier.clear()
                val generation = ++currentTrackGeneration
                scope.launch(Dispatchers.Main) {
                    if (currentTrackGeneration != generation) return@launch
                    if (playerConnection !== connection) return@launch
                    isSyncing = true
                    connection.allowInternalSync = true
                    try {
                        player.shuffleModeEnabled = false
                        if (!queue.isNullOrEmpty()) {
                            player.setMediaItems(queue.map { it.toMediaMetadata().toMediaItem() })
                        } else {
                            player.clearMediaItems()
                        }
                        connection.pause()
                        connection.service.queueTitle = queueTitle
                    } catch (e: Exception) {
                        Timber.tag(TAG).e(e, "Failed to apply empty playback state")
                    } finally {
                        connection.allowInternalSync = false
                        isSyncing = false
                    }
                }
                return
            }

            // Hold back play/seek updates for this track until it is loaded (and, without bypass, buffered by everyone).
            bufferBarrier.begin(currentTrack.id)
            val generation = ++currentTrackGeneration

            scope.launch(Dispatchers.Main) {
                if (currentTrackGeneration != generation) {
                    Timber.tag(TAG).d("Skipping stale track generation: $generation vs current $currentTrackGeneration (track ${currentTrack.id})")
                    return@launch
                }

                if (playerConnection !== connection) return@launch
                isSyncing = true
                connection.allowInternalSync = true

                try {
                    player.shuffleModeEnabled = false
                    val mediaItems =
                        canonicalPlaybackQueue(currentTrack, queue.orEmpty())
                            .map { it.toMediaMetadata().toMediaItem() }
                    player.setMediaItems(mediaItems, 0, initialPosition)
                    connection.seekTo(initialPosition)

                    try {
                        connection.service.queueTitle = queueTitle ?: context.getString(R.string.listen_together)
                    } catch (e: Exception) {
                        Timber.tag(TAG).e(e, "Failed to set queue title during applyPlaybackState")
                    }

                    if (bypassBuffer) {
                        var attempts = 0
                        while (player.playbackState != Player.STATE_READY && attempts < 100) {
                            delay(50)
                            attempts++
                        }
                        if (currentTrackGeneration != generation) return@launch

                        // Host updates that arrived while loading supersede the state this load started with.
                        val latest = bufferBarrier.pending?.takeIf { (it.currentTrackOrNull?.id ?: currentTrack.id) == currentTrack.id }
                        bufferBarrier.clear()
                        val targetPlaying = latest?.isPlaying ?: isPlaying
                        val anchorPosition = latest?.position ?: position
                        val anchorTime = latest?.lastUpdate?.takeIf { it > 0L } ?: effectiveAtServerTime

                        if (player.playbackState == Player.STATE_READY) {
                            val readyPosition = client.positionAtServerTime(anchorPosition, anchorTime, targetPlaying)
                            Timber.tag(TAG).d("Player ready after ${attempts * 50}ms, seeking to $readyPosition")
                            player.seekTo(readyPosition)
                            if (targetPlaying) {
                                connection.play()
                                startDriftCorrection(connection, currentTrack.id, anchorPosition, anchorTime, catchUp = true)
                            } else {
                                connection.pause()
                            }
                        } else {
                            Timber.tag(TAG).w("Player not ready after 5s timeout during bypass sync")
                        }
                    } else {
                        connection.pause()
                        if (bufferBarrier.trackId == currentTrack.id) {
                            bufferBarrier.updatePending { pending ->
                                pending ?: SyncStatePayload(
                                    currentTrack = currentTrack,
                                    isPlaying = isPlaying,
                                    position = position,
                                    lastUpdate = effectiveAtServerTime ?: 0L,
                                )
                            }
                        }
                        applyPendingSyncIfReady()
                        client.sendBufferReady(currentTrack.id)
                    }
                } catch (e: Exception) {
                    Timber.tag(TAG).e(e, "Error applying playback state")
                } finally {
                    connection.allowInternalSync = false
                    delay(200)
                    isSyncing = false
                }
            }
        }

        private fun syncToTrack(
            track: TrackInfo,
            shouldPlay: Boolean,
            position: Long,
        ) {
            Timber.tag(TAG).d("syncToTrack: ${track.title}, play: $shouldPlay, pos: $position")

            bufferBarrier.begin(track.id)
            val generation = ++currentTrackGeneration

            activeSyncJob?.cancel()
            activeSyncJob =
                scope.launch(Dispatchers.IO) {
                    try {
                        if (currentTrackGeneration != generation) {
                            isSyncing = false
                            return@launch
                        }

                        YouTube
                            .queue(listOf(track.id))
                            .onSuccess { queue ->
                                launch(Dispatchers.Main) {
                                    if (currentTrackGeneration != generation) {
                                        isSyncing = false
                                        return@launch
                                    }

                                    val connection =
                                        playerConnection ?: run {
                                            isSyncing = false
                                            return@launch
                                        }
                                    isSyncing = true
                                    connection.allowInternalSync = true
                                    try {
                                        connection.playQueue(
                                            YouTubeQueue(
                                                endpoint = WatchEndpoint(videoId = track.id),
                                                preloadItem = queue.firstOrNull()?.toMediaMetadata(),
                                            ),
                                        )
                                        connection.service.queueTitle = context.getString(R.string.listen_together)
                                    } catch (e: Exception) {
                                        Timber.tag(TAG).e(e, "Failed to start track queue")
                                    } finally {
                                        connection.allowInternalSync = false
                                    }

                                    var waitCount = 0
                                    while (waitCount < 40) { // Max 2 seconds (40 * 50ms)
                                        if (currentTrackGeneration != generation) {
                                            isSyncing = false
                                            return@launch
                                        }
                                        if (connection.player.playbackState == Player.STATE_READY) break
                                        delay(50)
                                        waitCount++
                                    }

                                    // The exact seek is deferred until the server signals BUFFER_COMPLETE.
                                    connection.pause()
                                    if (bufferBarrier.trackId == track.id) {
                                        bufferBarrier.updatePending { pending ->
                                            pending ?: SyncStatePayload(
                                                currentTrack = track,
                                                isPlaying = shouldPlay,
                                                position = position,
                                                lastUpdate = 0L,
                                            )
                                        }
                                    }
                                    applyPendingSyncIfReady()
                                    client.sendBufferReady(track.id)

                                    delay(100)
                                    isSyncing = false
                                }
                            }.onFailure { e ->
                                Timber.tag(TAG).e(e, "Failed to load track ${track.id}")
                                isSyncing = false
                            }
                    } catch (e: Exception) {
                        Timber.tag(TAG).e(e, "Error syncing to track")
                        isSyncing = false
                    }
                }
        }

        // Public API

        /**
         * Resume a saved session. Creating or joining a room opens the connection by itself.
         */
        fun connect() {
            client.connect()
        }

        /**
         * Leave any room and close the connection.
         */
        fun disconnect() {
            Timber.tag(TAG).d("Disconnecting from server")
            cleanup(endsGuestSession = true)
            _pendingInviteCode.value = null
            client.disconnect()
        }

        /**
         * Create a new room
         */
        fun createRoom(username: String) {
            Timber.tag(TAG).d("Creating room")
            client.createRoom(username)
        }

        /**
         * Join an existing room
         */
        fun joinRoom(
            roomCode: String,
            username: String,
        ) {
            Timber.tag(TAG).d("Joining room $roomCode")
            _pendingInviteCode.value = null
            client.joinRoom(roomCode, username)
        }

        /**
         * Leave the current room. A guest's playback pauses, since the music it was playing
         * belonged to the host.
         */
        fun leaveRoom() {
            Timber.tag(TAG).d("Leaving room")
            leaveAfterHandOverJob?.cancel()
            leaveAfterHandOverJob = null
            cleanup(endsGuestSession = true)
            client.leaveRoom()
        }

        /**
         * Makes [newHostId] the host, then leaves once the server confirmed the hand-over (or after
         * a short timeout, in which case the server picks the next host itself).
         */
        fun transferHostAndLeave(newHostId: String) {
            if (!isHost) {
                leaveRoom()
                return
            }
            leaveAfterHandOverJob?.cancel()
            leaveAfterHandOverJob =
                scope.launch {
                    delay(HAND_OVER_TIMEOUT_MS)
                    leaveRoom()
                }
            client.transferHost(newHostId)
        }

        /**
         * Records the room code from an opened invite link. Nothing is joined until the user
         * confirms with [acceptPendingInvite]. Returns false for an invalid code.
         */
        fun offerInvite(roomCode: String): Boolean {
            val code = RoomCodes.normalize(roomCode) ?: return false
            if (roomState.value?.roomCode.equals(code, ignoreCase = true)) return true
            _pendingInviteCode.value = code
            return true
        }

        fun acceptPendingInvite(username: String) {
            val code = _pendingInviteCode.getAndUpdate { null } ?: return
            client.joinRoom(code, username)
        }

        fun dismissPendingInvite() {
            _pendingInviteCode.value = null
        }

        /**
         * Approve a join request
         */
        fun approveJoin(userId: String) = client.approveJoin(userId)

        /**
         * Reject a join request
         */
        fun rejectJoin(
            userId: String,
            reason: String = ListenTogetherReasons.DECLINED,
        ) = client.rejectJoin(userId, reason)

        /**
         * Remove a user from the room; [reason] should be one of [ListenTogetherReasons].
         */
        fun kickUser(
            userId: String,
            reason: String = ListenTogetherReasons.REMOVED,
        ) = client.kickUser(userId, reason)

        /**
         * Block [username] permanently and remove them from the room.
         */
        fun blockAndKickUser(
            userId: String,
            username: String,
        ) {
            client.blockUser(username)
            client.kickUser(userId, ListenTogetherReasons.BLOCKED)
        }

        /**
         * Block a user permanently (internal list)
         */
        fun blockUser(username: String) = client.blockUser(username)

        /**
         * Unblock a previously blocked user
         */
        fun unblockUser(username: String) = client.unblockUser(username)

        /**
         * Transfer host role to another user
         */
        fun transferHost(newHostId: String) = client.transferHost(newHostId)

        private fun MediaMetadata.toTrackInfo(): TrackInfo =
            TrackInfo(
                id = id,
                title = title,
                artist = artists.joinToArtistString(getArtistSeparator(context)) { it.name },
                album = album?.title,
                // Unknown durations default to 3 minutes so guests still get a usable progress bar.
                duration = if (duration > 0) duration.toLong() * 1000 else 180000L,
                thumbnail = thumbnailUrl,
                suggestedBy = suggestedBy,
            )

        /**
         * Internal track change - bypasses isSyncing check for initial state sync
         */
        private fun sendTrackChangeInternal(metadata: MediaMetadata) {
            if (!isHost) return

            val trackInfo = metadata.toTrackInfo()
            Timber.tag(TAG).d("Sending track change: ${trackInfo.title}, duration: ${trackInfo.duration}")

            val connection = playerConnection
            val currentQueue =
                try {
                    connection?.let { upcomingQueueItems(it.queueWindows.value, it.currentWindowIndex.value).map { window -> window.toTrackInfo() } }
                } catch (e: Exception) {
                    Timber.tag(TAG).e(e, "Failed to get current queue")
                    null
                }

            val queueTitle = connection?.queueTitle?.value
            client.sendPlaybackAction(
                PlaybackActions.CHANGE_TRACK,
                queueTitle = queueTitle,
                trackInfo = trackInfo,
                queue = currentQueue,
            )
            if (currentQueue != null) sentQueue.markSent(queueTitle, currentQueue)
        }

        private fun startQueueSyncObservation(connection: PlayerConnection) {
            if (queueObserverJob?.isActive == true) return

            Timber.tag(TAG).d("Starting queue sync observation")
            queueObserverJob =
                scope.launch {
                    combine(connection.queueWindows, connection.currentWindowIndex) { windows, currentIndex ->
                        upcomingQueueItems(windows, currentIndex).map { it.toTrackInfo() }
                    }.distinctUntilChanged()
                        .collectLatest { tracks ->
                            if (!isHost || !isInRoom || isSyncing || playerConnection !== connection) return@collectLatest

                            delay(500) // Debounce rapid playlist manipulations

                            val queueTitle = connection.queueTitle.value
                            if (!sentQueue.differsFromLastSent(queueTitle, tracks)) return@collectLatest
                            Timber.tag(TAG).d("Sending SYNC_QUEUE with ${tracks.size} items")
                            client.sendPlaybackAction(
                                PlaybackActions.SYNC_QUEUE,
                                queueTitle = queueTitle,
                                queue = tracks,
                            )
                            sentQueue.markSent(queueTitle, tracks)
                        }
                }
        }

        private fun startVolumeSyncObservation(connection: PlayerConnection) {
            if (volumeObserverJob?.isActive == true) return

            Timber.tag(TAG).d("Starting volume sync observation")
            volumeObserverJob =
                scope.launch {
                    connection.service.playerVolume.collectLatest { volume ->
                        if (!isHost || !isInRoom || !syncHostVolumeEnabled.value || playerConnection !== connection) return@collectLatest

                        val normalized = volume.coerceIn(0f, 1f)
                        val last = lastSyncedVolume
                        if (last != null && abs(last - normalized) < 0.01f) return@collectLatest

                        lastSyncedVolume = normalized
                        client.sendPlaybackAction(PlaybackActions.SET_VOLUME, volume = normalized)
                    }
                }
        }

        private fun stopVolumeSyncObservation() {
            volumeObserverJob?.cancel()
            volumeObserverJob = null
            lastSyncedVolume = null
        }

        private fun stopQueueSyncObservation() {
            queueObserverJob?.cancel()
            queueObserverJob = null
            sentQueue.clear()
        }

        /**
         * While the host plays without any other change, re-send its position at most once per
         * [ANCHOR_REFRESH_INTERVAL_MS] so guests that joined late or drifted can re-anchor.
         */
        private fun startAnchorRefresh() {
            if (anchorRefreshJob?.isActive == true) return
            anchorRefreshJob =
                scope.launch {
                    var waitMs = ANCHOR_REFRESH_INTERVAL_MS
                    while (isActive) {
                        delay(waitMs)
                        waitMs = ANCHOR_REFRESH_INTERVAL_MS
                        if (!isHost || !isInRoom) continue
                        val player = currentPlayerOrNull() ?: continue
                        val playing = player.playWhenReady && player.playbackState == Player.STATE_READY
                        val now = SystemClock.elapsedRealtime()
                        if (shouldRefreshAnchor(now, lastAnchorSentAt, playing)) {
                            Timber.tag(TAG).d("Host anchor refresh at ${player.currentPosition}")
                            sendAnchor(PlaybackActions.PLAY, player.currentMediaItem?.mediaId, player.currentPosition)
                        } else if (playing) {
                            // Another anchor went out recently; wake up when this one is due.
                            waitMs = (ANCHOR_REFRESH_INTERVAL_MS - (now - lastAnchorSentAt)).coerceAtLeast(1_000L)
                        }
                    }
                }
        }

        private fun stopAnchorRefresh() {
            anchorRefreshJob?.cancel()
            anchorRefreshJob = null
        }

        private fun androidx.media3.common.Timeline.Window.toTrackInfo(): TrackInfo =
            mediaItem.metadata?.toTrackInfo() ?: TrackInfo("unknown", "Unknown", "Unknown", "", 0, "")

        private fun TrackInfo.toMediaMetadata(): MediaMetadata =
            MediaMetadata(
                id = id,
                title = title,
                artists = listOf(Artist(id = "", name = artist)),
                album = album.takeIf(String::isNotEmpty)?.let { Album(id = "", title = it) },
                duration = (duration / 1000).toInt(),
                thumbnailUrl = thumbnail.takeIf(String::isNotEmpty),
                suggestedBy = suggestedBy.takeIf(String::isNotEmpty),
            )

        /**
         * Request sync state from server (for guests to re-sync)
         * Call this when a guest presses play/pause to sync with host
         */
        fun requestSync() {
            if (!isInRoom || isHost) {
                Timber.tag(TAG).d("requestSync: not applicable (isInRoom=$isInRoom, isHost=$isHost)")
                return
            }
            client.requestSync()
        }

        /**
         * Clear logs
         */
        fun clearLogs() = client.clearLogs()

        // Suggestions API

        /**
         * Suggest the given track to the host (guest only)
         */
        fun suggestTrack(track: TrackInfo) = client.suggestTrack(track)

        /**
         * Approve a suggestion (host only)
         */
        fun approveSuggestion(suggestionId: String) {
            if (!isHost) return
            client.approveSuggestion(suggestionId)
        }

        /**
         * Reject a suggestion (host only)
         */
        fun rejectSuggestion(suggestionId: String) {
            val trackId = pendingSuggestions.value.firstOrNull { it.suggestionId == suggestionId }?.trackInfo?.id
            client.rejectSuggestion(suggestionId, trackId?.let(ListenTogetherReasons::declinedSuggestion))
        }

        /**
         * Force reconnection to server (for manual recovery)
         */
        fun forceReconnect() {
            client.forceReconnect()
        }

        /**
         * Get persisted room code if available
         */
        fun getPersistedRoomCode(): String? = client.getPersistedRoomCode()

        /**
         * Get current session age
         */
        fun getSessionAge(): Long = client.getSessionAge()
    }
