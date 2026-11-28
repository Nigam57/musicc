/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.listentogether

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.PowerManager
import android.os.SystemClock
import androidx.annotation.RequiresPermission
import androidx.annotation.StringRes
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.getSystemService
import com.google.protobuf.MessageLite
import com.metrolist.music.R
import com.metrolist.music.constants.ListenTogetherAutoApprovalKey
import com.metrolist.music.constants.ListenTogetherAutoApproveSuggestionsKey
import com.metrolist.music.constants.ListenTogetherBlockedUsersKey
import com.metrolist.music.constants.ListenTogetherIsHostKey
import com.metrolist.music.constants.ListenTogetherRoomCodeKey
import com.metrolist.music.constants.ListenTogetherServerUrlKey
import com.metrolist.music.constants.ListenTogetherSessionTimestampKey
import com.metrolist.music.constants.ListenTogetherSessionTokenKey
import com.metrolist.music.constants.ListenTogetherUserIdKey
import com.metrolist.music.constants.ListenTogetherUsernameKey
import com.metrolist.music.utils.NetworkConnectivityObserver
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.get
import com.metrolist.music.utils.safeDataStoreEdit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import timber.log.Timber
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Connection state for the Listen Together feature
 */
enum class ConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    ERROR,
}

/**
 * Room role for the current user
 */
enum class RoomRole {
    HOST,
    GUEST,
    NONE,
}

/**
 * Log entry for debugging
 */
data class LogEntry(
    val timestamp: String,
    val level: LogLevel,
    val message: String,
    val details: String? = null,
)

enum class LogLevel {
    INFO,
    WARNING,
    ERROR,
    DEBUG,
}

/**
 * Room action to send once the socket opened for it is connected
 */
sealed class PendingAction {
    data class CreateRoom(
        val username: String,
    ) : PendingAction()

    data class JoinRoom(
        val roomCode: String,
        val username: String,
    ) : PendingAction()
}

/**
 * A create or join the user started that has not produced a room yet. [Joining.awaitingApproval]
 * is true once JOIN_ROOM reached the server and the host has to decide.
 */
sealed interface RoomRequest {
    data object Creating : RoomRequest

    data class Joining(
        val roomCode: String,
        val awaitingApproval: Boolean,
    ) : RoomRequest
}

/** A song this guest suggested in the current room, kept so the guest can see what became of it. */
data class OwnSuggestion(
    val track: TrackInfo,
    val outcome: Outcome,
) {
    enum class Outcome { PENDING, ADDED, NOT_ADDED }
}

/**
 * Reason codes sent over the wire instead of display text, so the receiving app can show them in
 * its own language. Unknown reasons (older apps, other servers) fall back to generic text.
 */
object ListenTogetherReasons {
    const val REMOVED = "removed"
    const val BLOCKED = "blocked"
    const val DECLINED = "declined"

    /** A declined suggestion carries the track id after this prefix; the protocol has no other way to name it. */
    const val SUGGESTION_DECLINED_PREFIX = "declined:"

    /** Sent by the Neuma server as the kick reason when it closes a room. */
    const val ROOM_CLOSED = "Room is no longer available"

    fun declinedSuggestion(trackId: String): String = SUGGESTION_DECLINED_PREFIX + trackId

    fun declinedSuggestionTrackId(reason: String?): String? =
        reason?.takeIf { it.startsWith(SUGGESTION_DECLINED_PREFIX) }?.removePrefix(SUGGESTION_DECLINED_PREFIX)?.takeIf(String::isNotEmpty)
}

/**
 * Event types for the Listen Together client
 */
sealed class ListenTogetherEvent {
    // Connection events
    data class Connected(
        val userId: String,
    ) : ListenTogetherEvent()

    data object Disconnected : ListenTogetherEvent()

    data class ConnectionError(
        val error: String,
    ) : ListenTogetherEvent()

    data class Reconnecting(
        val attempt: Int,
        val maxAttempts: Int,
    ) : ListenTogetherEvent()

    // Room events
    data class RoomCreated(
        val roomCode: String,
        val userId: String,
    ) : ListenTogetherEvent()

    data class JoinRequestReceived(
        val userId: String,
        val username: String,
    ) : ListenTogetherEvent()

    data class JoinApproved(
        val roomCode: String,
        val userId: String,
        val state: RoomState,
    ) : ListenTogetherEvent()

    /** [roomNotFound] is true when the code matched no room, as opposed to the host declining. */
    data class JoinRejected(
        val reason: String,
        val roomNotFound: Boolean = false,
    ) : ListenTogetherEvent()

    data class UserJoined(
        val userId: String,
        val username: String,
    ) : ListenTogetherEvent()

    data class UserLeft(
        val userId: String,
        val username: String,
    ) : ListenTogetherEvent()

    data class HostChanged(
        val newHostId: String,
        val newHostName: String,
    ) : ListenTogetherEvent()

    data class Kicked(
        val reason: String,
    ) : ListenTogetherEvent()

    data class Reconnected(
        val roomCode: String,
        val userId: String,
        val state: RoomState,
        val isHost: Boolean,
    ) : ListenTogetherEvent()

    data class UserReconnected(
        val userId: String,
        val username: String,
    ) : ListenTogetherEvent()

    data class UserDisconnected(
        val userId: String,
        val username: String,
    ) : ListenTogetherEvent()

    // Playback events
    data class PlaybackSync(
        val action: PlaybackActionPayload,
    ) : ListenTogetherEvent()

    data class BufferWait(
        val trackId: String,
        val waitingFor: List<String>,
    ) : ListenTogetherEvent()

    data class BufferComplete(
        val trackId: String,
    ) : ListenTogetherEvent()

    data class SyncStateReceived(
        val state: SyncStatePayload,
    ) : ListenTogetherEvent()

    // Suggestion outcomes for the guest who suggested
    data class SuggestionSent(
        val title: String,
    ) : ListenTogetherEvent()

    data class SuggestionApproved(
        val title: String,
    ) : ListenTogetherEvent()

    /** [title] is null when the declined suggestion could not be matched to one of ours. */
    data class SuggestionRejected(
        val title: String?,
    ) : ListenTogetherEvent()

    // Error events
    /** [failure] is set when the error ended a create or join attempt; the request is gone by then. */
    data class ServerError(
        val code: String,
        val message: String,
        val failure: RoomRequestFailure? = null,
    ) : ListenTogetherEvent()
}

/** Applies a host playback action to the room snapshot the client keeps for the UI and the manager. */
internal fun RoomState.withPlaybackAction(payload: PlaybackActionPayload): RoomState {
    val hasRevision = payload.revision > 0L
    val updated =
        when (payload.action) {
            PlaybackActions.PLAY, PlaybackActions.PAUSE -> {
                copy(
                    isPlaying = payload.action == PlaybackActions.PLAY,
                    position = payload.positionOrNull ?: position,
                    lastUpdate = payload.serverTimeOrNull ?: lastUpdate,
                )
            }

            PlaybackActions.SEEK -> {
                copy(
                    position = payload.positionOrNull ?: position,
                    lastUpdate = payload.serverTimeOrNull ?: lastUpdate,
                )
            }

            PlaybackActions.CHANGE_TRACK -> {
                copy(
                    currentTrack = payload.trackInfoOrNull,
                    isPlaying = false,
                    position = 0,
                    lastUpdate = payload.serverTimeOrNull ?: lastUpdate,
                    queue = if (hasRevision) payload.queue.orEmpty() else queue,
                )
            }

            PlaybackActions.QUEUE_ADD -> {
                val track = payload.trackInfoOrNull
                when {
                    track == null -> this
                    hasRevision -> copy(queue = payload.queue.orEmpty())
                    payload.insertNext -> copy(queue = listOf(track) + queue)
                    else -> copy(queue = queue + track)
                }
            }

            PlaybackActions.QUEUE_REMOVE -> {
                val id = payload.trackIdOrNull
                when {
                    id == null -> this
                    hasRevision -> copy(queue = payload.queue.orEmpty())
                    else -> copy(queue = queue.filter { it.id != id })
                }
            }

            PlaybackActions.QUEUE_CLEAR -> copy(queue = if (hasRevision) payload.queue.orEmpty() else emptyList())

            PlaybackActions.SYNC_QUEUE -> copy(queue = payload.queue.orEmpty())

            PlaybackActions.SET_VOLUME -> payload.volumeOrNull?.let { copy(volume = it.coerceIn(0f, 1f)) } ?: this

            else -> this
        }
    return if (payload.revision > updated.revision) updated.copy(revision = payload.revision) else updated
}

/**
 * WebSocket client for Listen Together feature.
 *
 * There is no idle connection: a socket is opened only to create, join or resume a room and is
 * closed when the user leaves, so an idle app never costs the server anything.
 */
@Singleton
class ListenTogetherClient
    @Inject
    constructor(
        private val context: Context,
    ) {
        companion object {
            private const val TAG = "ListenTogether"
            private val DEFAULT_SERVER_URL = ListenTogetherServers.defaultServerUrl
            private const val MAX_RECONNECT_ATTEMPTS = 15
            private const val INITIAL_RECONNECT_DELAY_MS = 1000L
            private const val MAX_RECONNECT_DELAY_MS = 120000L
            private const val PROTOCOL_PING_INTERVAL_S = 20L
            private const val INITIAL_CLOCK_SYNC_PINGS = 3
            private const val INITIAL_CLOCK_SYNC_INTERVAL_MS = 250L
            private const val WAKE_LOCK_TIMEOUT_MS = 10 * 60 * 1000L

            // Well inside WAKE_LOCK_TIMEOUT_MS, so the lock never lapses between renewals.
            private const val WAKE_LOCK_RENEW_INTERVAL_MS = 5 * 60 * 1000L
            private const val MAX_LOG_ENTRIES = 200
            private const val SESSION_GRACE_PERIOD_MS = 10 * 60 * 1000L
            private const val MAX_ERROR_BODY_BYTES = 4096L
            private const val NORMAL_CLOSURE = 1000

            // Notification constants
            private const val NOTIFICATION_CHANNEL_ID = "listen_together_channel"
            const val ACTION_APPROVE_JOIN = "com.metrolist.music.LISTEN_TOGETHER_APPROVE_JOIN"
            const val ACTION_REJECT_JOIN = "com.metrolist.music.LISTEN_TOGETHER_REJECT_JOIN"
            const val ACTION_APPROVE_SUGGESTION = "com.metrolist.music.LISTEN_TOGETHER_APPROVE_SUGGESTION"
            const val ACTION_REJECT_SUGGESTION = "com.metrolist.music.LISTEN_TOGETHER_REJECT_SUGGESTION"
            const val EXTRA_USER_ID = "extra_user_id"
            const val EXTRA_SUGGESTION_ID = "extra_suggestion_id"
            const val EXTRA_NOTIFICATION_ID = "extra_notification_id"

            @Volatile
            private var instance: ListenTogetherClient? = null

            fun getInstance(): ListenTogetherClient? = instance

            fun setInstance(client: ListenTogetherClient) {
                instance = client
            }
        }

        // Initialized before the init block, which launches coroutines on it.
        private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

        // Declared BEFORE the init block (which launches observeNetworkChanges) so the lazy
        // delegate is initialized by the time that coroutine runs (init-order NPE otherwise).
        private val connectivityObserver: NetworkConnectivityObserver? by lazy {
            try {
                NetworkConnectivityObserver(context)
            } catch (e: Exception) {
                Timber.tag(TAG).e(e, "Failed to create NetworkConnectivityObserver")
                null
            }
        }

        @Volatile
        private var isNetworkAvailable =
            try {
                connectivityObserver?.isCurrentlyConnected() ?: true
            } catch (e: Exception) {
                true
            }

        // State flows - initialized before init block to avoid NullPointerException when accessing log()
        private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
        val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

        private val _availability = MutableStateFlow<ListenTogetherAvailability>(ListenTogetherAvailability.Available)

        /** [ListenTogetherAvailability.Busy] after the server refused the upgrade for the rest of the day. */
        val availability: StateFlow<ListenTogetherAvailability> = _availability.asStateFlow()

        private val _roomState = MutableStateFlow<RoomState?>(null)
        val roomState: StateFlow<RoomState?> = _roomState.asStateFlow()

        private val _role = MutableStateFlow(RoomRole.NONE)
        val role: StateFlow<RoomRole> = _role.asStateFlow()

        private val _userId = MutableStateFlow<String?>(null)
        val userId: StateFlow<String?> = _userId.asStateFlow()

        private val _pendingJoinRequests = MutableStateFlow<List<JoinRequestPayload>>(emptyList())
        val pendingJoinRequests: StateFlow<List<JoinRequestPayload>> = _pendingJoinRequests.asStateFlow()

        private val _bufferingUsers = MutableStateFlow<List<String>>(emptyList())
        val bufferingUsers: StateFlow<List<String>> = _bufferingUsers.asStateFlow()

        // Suggestions: pending items visible to host
        private val _pendingSuggestions = MutableStateFlow<List<SuggestionReceivedPayload>>(emptyList())
        val pendingSuggestions: StateFlow<List<SuggestionReceivedPayload>> = _pendingSuggestions.asStateFlow()

        // Blocked usernames (internal list for privacy)
        private val _blockedUsernames = MutableStateFlow<Set<String>>(emptySet())
        val blockedUsernames: StateFlow<Set<String>> = _blockedUsernames.asStateFlow()

        private val _roomRequest = MutableStateFlow<RoomRequest?>(null)

        /** The create/join in progress, or null once it produced a room or failed. */
        val roomRequest: StateFlow<RoomRequest?> = _roomRequest.asStateFlow()

        private val _networkAvailable = MutableStateFlow(isNetworkAvailable)
        val networkAvailable: StateFlow<Boolean> = _networkAvailable.asStateFlow()

        private val _ownSuggestions = MutableStateFlow<List<OwnSuggestion>>(emptyList())

        /** Songs the local guest suggested in this room, newest last. */
        val ownSuggestions: StateFlow<List<OwnSuggestion>> = _ownSuggestions.asStateFlow()

        private val _logs = MutableStateFlow<List<LogEntry>>(emptyList())
        val logs: StateFlow<List<LogEntry>> = _logs.asStateFlow()

        // Event flow
        private val _events = MutableSharedFlow<ListenTogetherEvent>()
        val events: SharedFlow<ListenTogetherEvent> = _events.asSharedFlow()
        private val eventQueue = Channel<ListenTogetherEvent>(Channel.UNLIMITED)

        // Used from [loadPersistedSession] launched in init — must be declared before init (Kotlin
        // initialization order + IO thread can run the coroutine before later properties run).
        private val json =
            Json {
                ignoreUnknownKeys = true
                encodeDefaults = true
            }

        // Session saves and clears run in order, so a quick join-then-leave cannot leave a stale session on disk.
        private val sessionPersistence = Dispatchers.IO.limitedParallelism(1)

        /**
         * Incremented when the user explicitly starts create/join so a late-finishing
         * [loadPersistedSession] cannot restore disk state over that intent (would make
         * the socket send RECONNECT instead of the pending action).
         */
        private val sessionApplyGeneration = AtomicInteger(0)

        // Message codec - uses Protobuf with compression enabled
        private val codec = MessageCodec(true)
        private val serverClock = ServerClock(SystemClock::elapsedRealtime)
        private val pingSequence = AtomicLong(0L)
        private val lastPlaybackRevision = AtomicLong(0L)

        private val socketGenerations = SocketGeneration()

        @Volatile
        private var webSocket: WebSocket? = null
        private var clockSyncJob: Job? = null
        private var reconnectJob: Job? = null

        @Volatile
        private var reconnectAttempts = 0

        // Session info for reconnection
        @Volatile
        private var sessionToken: String? = null

        @Volatile
        private var storedUsername: String? = null

        @Volatile
        private var storedRoomCode: String? = null

        @Volatile
        private var wasHost: Boolean = false

        @Volatile
        private var sessionStartTime: Long = 0

        // Room action to send once the socket opened for it is connected
        @Volatile
        private var pendingAction: PendingAction? = null

        // A JOIN_ROOM waiting for the host's decision; resent if the socket drops meanwhile
        @Volatile
        private var inFlightJoin: PendingAction.JoinRoom? = null

        // Keeps the CPU awake for the socket while the user is in a room (screen off, app backgrounded)
        private var wakeLock: PowerManager.WakeLock? = null

        // Notification IDs for join requests and suggestions, so UI actions can dismiss them
        private val joinRequestNotifications = ConcurrentHashMap<String, Int>()
        private val suggestionNotifications = ConcurrentHashMap<String, Int>()

        private val client =
            OkHttpClient
                .Builder()
                .connectTimeout(30, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                // WebSocket protocol pings keep the socket alive and are free on Cloudflare.
                .pingInterval(PROTOCOL_PING_INTERVAL_S, TimeUnit.SECONDS)
                .build()

        init {
            setInstance(this)
            ensureNotificationChannel()
            scope.launch {
                for (event in eventQueue) {
                    _events.emit(event)
                }
            }
            scope.launch {
                loadPersistedSession()
                observeNetworkChanges()
                resumePersistedSession()
            }
        }

        private fun emitEvent(event: ListenTogetherEvent) {
            if (eventQueue.trySend(event).isFailure) {
                log(LogLevel.ERROR, "Failed to queue Listen Together event", event::class.simpleName)
            }
        }

        private fun string(
            @StringRes id: Int,
            vararg args: Any,
        ): String = context.getString(id, *args)


        /**
         * Observe network changes to trigger reconnections
         */
        private fun observeNetworkChanges() {
            scope.launch {
                try {
                    val observer = connectivityObserver ?: return@launch
                    observer.networkStatus.collect { available: Boolean ->
                        val previous = isNetworkAvailable
                        isNetworkAvailable = available
                        _networkAvailable.value = available

                        if (available && !previous) {
                            // A pending backoff may still be tens of seconds away; the network is back now.
                            if (shouldReconnectOnNetworkAvailable(_connectionState.value, shouldReconnect(), isBusyNow())) {
                                log(LogLevel.INFO, "Network restored, reconnecting")
                                reconnectAttempts = 0
                                reopenSocket()
                            }
                        } else if (!available && previous) {
                            log(LogLevel.WARNING, "Network lost")
                        }
                    }
                } catch (e: Exception) {
                    Timber.tag(TAG).e(e, "Error observing network changes")
                }
            }
        }

        /**
         * Load persisted session information from storage
         */
        private fun loadPersistedSession() {
            val generationAtLoadStart = sessionApplyGeneration.get()
            try {
                val token = context.dataStore.get(ListenTogetherSessionTokenKey, "")
                val roomCode = context.dataStore.get(ListenTogetherRoomCodeKey, "")
                val userId = context.dataStore.get(ListenTogetherUserIdKey, "")
                val isHost = context.dataStore.get(ListenTogetherIsHostKey, false)
                val timestamp = context.dataStore.get(ListenTogetherSessionTimestampKey, 0L)

                if (token.isNotEmpty() && roomCode.isNotEmpty() &&
                    (System.currentTimeMillis() - timestamp < SESSION_GRACE_PERIOD_MS)
                ) {
                    if (generationAtLoadStart != sessionApplyGeneration.get()) {
                        log(
                            LogLevel.INFO,
                            "Skipping persisted session restore",
                            "User started a new room flow before restore completed",
                        )
                        return
                    }
                    sessionToken = token
                    storedRoomCode = roomCode
                    storedUsername = savedUsername()
                    _userId.value = userId.ifEmpty { null }
                    wasHost = isHost
                    sessionStartTime = timestamp
                    log(LogLevel.INFO, "Loaded persisted session", "Room: $roomCode, Host: $isHost")
                } else if (token.isNotEmpty()) {
                    if (generationAtLoadStart != sessionApplyGeneration.get()) {
                        return
                    }
                    log(LogLevel.WARNING, "Session expired", "Age: ${System.currentTimeMillis() - timestamp}ms")
                    clearPersistedSession()
                }
            } catch (e: Exception) {
                log(LogLevel.ERROR, "Failed to load persisted session", e.message)
            }

            loadBlockedUsernames()
            migrateServerUrl()
        }

        /** A session saved within the server's grace period is resumed after a process restart. */
        private fun resumePersistedSession() {
            if (!hasPersistedSession || _connectionState.value != ConnectionState.DISCONNECTED) return
            log(LogLevel.INFO, "Resuming saved session", "Room: $storedRoomCode")
            reopenSocket()
        }

        private fun savedUsername(): String? = context.dataStore.get(ListenTogetherUsernameKey, "").takeIf { it.isNotBlank() }

        /**
         * Load blocked usernames from storage
         */
        private fun loadBlockedUsernames() {
            try {
                val blockedJson = context.dataStore.get(ListenTogetherBlockedUsersKey, "")
                val blockedList =
                    if (blockedJson.isNotEmpty()) {
                        json.decodeFromString<List<String>>(blockedJson)
                    } else {
                        emptyList()
                    }
                _blockedUsernames.value = blockedList.toSet()
            } catch (e: Exception) {
                log(LogLevel.ERROR, "Failed to load blocked usernames", e.message)
                _blockedUsernames.value = emptySet()
            }
        }

        /**
         * Save blocked usernames to storage
         */
        private suspend fun saveBlockedUsernames() {
            try {
                val blockedJson = json.encodeToString(_blockedUsernames.value.toList())
                context.safeDataStoreEdit { preferences ->
                    preferences[ListenTogetherBlockedUsersKey] = blockedJson
                }
            } catch (e: Exception) {
                log(LogLevel.ERROR, "Failed to save blocked usernames", e.message)
            }
        }

        /** Blank server URLs (older builds could store one) fall back to the default server. */
        private fun migrateServerUrl() {
            try {
                val configuredUrl = context.dataStore.get(ListenTogetherServerUrlKey, DEFAULT_SERVER_URL)
                if (configuredUrl.isBlank()) {
                    log(LogLevel.INFO, "Resetting blank server URL", DEFAULT_SERVER_URL)
                    scope.launch {
                        context.safeDataStoreEdit { preferences ->
                            preferences[ListenTogetherServerUrlKey] = DEFAULT_SERVER_URL
                        }
                    }
                }
            } catch (e: Exception) {
                log(LogLevel.ERROR, "Failed to migrate server URL", e.message)
            }
        }

        /**
         * Save current session information to persistent storage
         */
        private fun savePersistedSession() {
            val token = sessionToken ?: return
            val roomCode = storedRoomCode.orEmpty()
            val userId = _userId.value.orEmpty()
            val isHost = wasHost
            scope.launch(sessionPersistence) {
                try {
                    context.safeDataStoreEdit { preferences ->
                        preferences[ListenTogetherSessionTokenKey] = token
                        preferences[ListenTogetherRoomCodeKey] = roomCode
                        preferences[ListenTogetherUserIdKey] = userId
                        preferences[ListenTogetherIsHostKey] = isHost
                        preferences[ListenTogetherSessionTimestampKey] = System.currentTimeMillis()
                    }
                } catch (e: Exception) {
                    log(LogLevel.ERROR, "Failed to save persisted session", e.message)
                }
            }
        }

        /**
         * Clear persisted session information
         */
        private fun clearPersistedSession() {
            scope.launch(sessionPersistence) {
                try {
                    context.safeDataStoreEdit { preferences ->
                        preferences.remove(ListenTogetherSessionTokenKey)
                        preferences.remove(ListenTogetherRoomCodeKey)
                        preferences.remove(ListenTogetherUserIdKey)
                        preferences.remove(ListenTogetherIsHostKey)
                        preferences.remove(ListenTogetherSessionTimestampKey)
                    }
                } catch (e: Exception) {
                    log(LogLevel.ERROR, "Failed to clear persisted session", e.message)
                }
            }
        }

        private fun getServerUrl(): String =
            context.dataStore
                .get(ListenTogetherServerUrlKey, DEFAULT_SERVER_URL)
                .trim()
                .ifEmpty { DEFAULT_SERVER_URL }

        /**
         * Calculate exponential backoff delay with jitter
         */
        private fun calculateBackoffDelay(attempt: Int): Long {
            val exponentialDelay = INITIAL_RECONNECT_DELAY_MS * (2 shl (minOf(attempt - 1, 4)))
            val cappedDelay = minOf(exponentialDelay, MAX_RECONNECT_DELAY_MS)
            // Add 0-20% jitter to prevent thundering herd
            val jitter = (cappedDelay * 0.2 * Math.random()).toLong()
            return cappedDelay + jitter
        }

        private fun log(
            level: LogLevel,
            message: String,
            details: String? = null,
        ) {
            val timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss.SSS"))
            val entry = LogEntry(timestamp, level, message, details)
            _logs.update { (it + entry).takeLast(MAX_LOG_ENTRIES) }

            when (level) {
                LogLevel.ERROR -> Timber.tag(TAG).e("$message ${details ?: ""}")
                LogLevel.WARNING -> Timber.tag(TAG).w("$message ${details ?: ""}")
                LogLevel.DEBUG -> Timber.tag(TAG).d("$message ${details ?: ""}")
                LogLevel.INFO -> Timber.tag(TAG).i("$message ${details ?: ""}")
            }
        }

        /** Per-message tracing goes to logcat only, so the in-app log list is not rebuilt for every frame. */
        private fun trace(message: String) {
            Timber.tag(TAG).v(message)
        }

        fun clearLogs() {
            _logs.value = emptyList()
        }

        private fun shouldReconnect(): Boolean = sessionToken != null || _roomState.value != null || pendingAction != null

        private fun isBusyNow(): Boolean = DailyLimitPolicy.isStillBusy(_availability.value, System.currentTimeMillis())

        /** Reports the daily-limit message instead of opening a socket that would be refused anyway. */
        private fun rejectIfBusy(): Boolean {
            val busy = _availability.value as? ListenTogetherAvailability.Busy ?: return false
            if (System.currentTimeMillis() >= busy.retryAtEpochMs) {
                _availability.value = ListenTogetherAvailability.Available
                return false
            }
            emitEvent(ListenTogetherEvent.ConnectionError(busy.message(context)))
            return true
        }

        /**
         * Resume a saved session. Rooms are created and joined with [createRoom] and [joinRoom],
         * which open their own socket, so this does nothing without a session or pending action.
         */
        fun connect() {
            val state = _connectionState.value
            if (state == ConnectionState.CONNECTED || state == ConnectionState.CONNECTING) {
                log(LogLevel.DEBUG, "Already connected or connecting")
                return
            }
            if (!shouldReconnect()) {
                log(LogLevel.DEBUG, "Nothing to connect for", "Sockets open on create/join")
                return
            }
            if (rejectIfBusy()) return
            reconnectAttempts = 0
            reopenSocket()
        }

        /** Reopens the socket for whatever the client is currently trying to do. */
        private fun reopenSocket() {
            val action = pendingAction
            val roomCode =
                when {
                    sessionToken != null && storedRoomCode != null -> storedRoomCode
                    action is PendingAction.JoinRoom -> action.roomCode
                    action is PendingAction.CreateRoom -> null
                    else -> return
                }
            openSocket(roomCode)
        }

        /** Opens a fresh socket routed to [roomCode], or to a new room when it is null. */
        @Synchronized
        private fun openSocket(roomCode: String?) {
            reconnectJob?.cancel()
            reconnectJob = null
            stopClockSync()
            val generation = socketGenerations.next()
            webSocket?.close(NORMAL_CLOSURE, null)
            webSocket = null

            _connectionState.value = ConnectionState.CONNECTING
            serverClock.reset()
            val url = socketUrlFor(getServerUrl(), roomCode)
            log(LogLevel.INFO, "Connecting to server", url)

            val request =
                try {
                    Request
                        .Builder()
                        .url(url)
                        .header("User-Agent", context.packageName)
                        .build()
                } catch (e: IllegalArgumentException) {
                    log(LogLevel.ERROR, "Invalid server URL", url)
                    _connectionState.value = ConnectionState.ERROR
                    pendingAction = null
                    _roomRequest.value = null
                    emitEvent(ListenTogetherEvent.ConnectionError(string(R.string.listen_together_invalid_server_url)))
                    return
                }

            webSocket = client.newWebSocket(request, GenerationGuardedListener(socketGenerations, generation, SocketCallbacks()))
        }

        /** Callbacks for the current socket; [GenerationGuardedListener] drops those of replaced sockets. */
        private inner class SocketCallbacks : WebSocketListener() {
            override fun onOpen(
                webSocket: WebSocket,
                response: Response,
            ) {
                // onOpen can run before newWebSocket() has returned to openSocket().
                this@ListenTogetherClient.webSocket = webSocket
                log(LogLevel.INFO, "Connected to server")
                _connectionState.value = ConnectionState.CONNECTED
                _availability.value = ListenTogetherAvailability.Available
                reconnectAttempts = 0
                startClockSync()

                val token = sessionToken
                if (token != null && storedRoomCode != null) {
                    log(LogLevel.INFO, "Resuming previous session", "Room: $storedRoomCode")
                    sendMessage(MessageTypes.RECONNECT, ReconnectPayload(token))
                } else {
                    executePendingAction()
                }
            }

            override fun onMessage(
                webSocket: WebSocket,
                bytes: okio.ByteString,
            ) {
                handleMessage(bytes.toByteArray())
            }

            override fun onClosing(
                webSocket: WebSocket,
                code: Int,
                reason: String,
            ) {
                log(LogLevel.INFO, "Server closing connection", "Code: $code, Reason: $reason")
                webSocket.close(NORMAL_CLOSURE, null)
            }

            override fun onClosed(
                webSocket: WebSocket,
                code: Int,
                reason: String,
            ) {
                log(LogLevel.INFO, "Connection closed", "Code: $code, Reason: $reason")
                handleDisconnect()
            }

            override fun onFailure(
                webSocket: WebSocket,
                t: Throwable,
                response: Response?,
            ) {
                val statusCode = response?.code
                val body = runCatching { response?.peekBody(MAX_ERROR_BODY_BYTES)?.string() }.getOrNull()
                log(LogLevel.ERROR, "Connection failure", "${t.message} (HTTP ${statusCode ?: "-"})")
                if (DailyLimitPolicy.isDailyLimitResponse(statusCode, body)) {
                    enterBusyState()
                } else {
                    handleConnectionFailure(t)
                }
            }
        }

        private fun executePendingAction() {
            val action = pendingAction ?: return
            pendingAction = null

            when (action) {
                is PendingAction.CreateRoom -> {
                    log(LogLevel.INFO, "Creating room", action.username)
                    sendMessage(MessageTypes.CREATE_ROOM, CreateRoomPayload(action.username))
                }

                is PendingAction.JoinRoom -> {
                    log(LogLevel.INFO, "Joining room", "${action.roomCode} as ${action.username}")
                    inFlightJoin = action
                    sendMessage(MessageTypes.JOIN_ROOM, JoinRoomPayload(action.roomCode, action.username))
                    _roomRequest.value = RoomRequest.Joining(action.roomCode, awaitingApproval = true)
                }
            }
        }

        /** Closes the current socket on purpose; its late callbacks are ignored. */
        @Synchronized
        private fun closeSocket(reason: String?) {
            reconnectJob?.cancel()
            reconnectJob = null
            stopClockSync()
            socketGenerations.invalidate()
            webSocket?.close(NORMAL_CLOSURE, reason)
            webSocket = null
            serverClock.reset()
            _connectionState.value = ConnectionState.DISCONNECTED
        }

        /** Forgets the room and the saved session, e.g. after leaving or being kicked. */
        private fun clearRoomSession() {
            sessionToken = null
            storedRoomCode = null
            wasHost = false
            sessionStartTime = 0
            pendingAction = null
            inFlightJoin = null
            lastPlaybackRevision.set(0L)
            _roomState.value = null
            _role.value = RoomRole.NONE
            _userId.value = null
            _pendingJoinRequests.value = emptyList()
            _pendingSuggestions.value = emptyList()
            _bufferingUsers.value = emptyList()
            _roomRequest.value = null
            _ownSuggestions.value = emptyList()
            dismissAllNotifications()
            clearPersistedSession()
            reconnectAttempts = 0
            releaseWakeLock()
        }

        /**
         * Disconnect from the server, leaving the current room if there is one.
         */
        fun disconnect() {
            log(LogLevel.INFO, "Disconnecting from server")
            if (_roomState.value != null) sendMessageNoPayload(MessageTypes.LEAVE_ROOM)
            closeSocket("User disconnected")
            clearRoomSession()
            storedUsername = null
            emitEvent(ListenTogetherEvent.Disconnected)
        }

        private fun startClockSync() {
            clockSyncJob?.cancel()
            clockSyncJob =
                scope.launch {
                    repeat(INITIAL_CLOCK_SYNC_PINGS) {
                        sendTimeSyncPing()
                        delay(INITIAL_CLOCK_SYNC_INTERVAL_MS)
                    }
                    var lastPingAt = SystemClock.elapsedRealtime()
                    while (isActive) {
                        delay(WAKE_LOCK_RENEW_INTERVAL_MS)
                        if (_roomState.value == null) continue
                        // The wake lock times out on its own; renew it only while still in a room.
                        acquireWakeLock()
                        val now = SystemClock.elapsedRealtime()
                        if (isClockSyncDue(now, lastPingAt)) {
                            sendTimeSyncPing()
                            lastPingAt = now
                        }
                    }
                }
        }

        private fun stopClockSync() {
            clockSyncJob?.cancel()
            clockSyncJob = null
        }

        private fun sendTimeSyncPing() {
            sendMessage(
                MessageTypes.PING,
                PingPayload(
                    clientTime = SystemClock.elapsedRealtime(),
                    sequence = pingSequence.incrementAndGet(),
                ),
            )
        }

        internal fun serverTimeNow(): Long? = serverClock.now()

        internal fun positionAtServerTime(
            position: Long,
            effectiveAtServerTime: Long?,
            isPlaying: Boolean,
        ): Long = serverClock.positionAt(position, effectiveAtServerTime, isPlaying)

        private fun acceptPlaybackRevision(revision: Long): Boolean {
            if (revision <= 0L) return true
            while (true) {
                val current = lastPlaybackRevision.get()
                if (revision < current) return false
                if (revision == current || lastPlaybackRevision.compareAndSet(current, revision)) return true
            }
        }

        @Synchronized
        private fun acquireWakeLock() {
            if (_roomState.value == null) return
            val lock =
                wakeLock ?: context
                    .getSystemService<PowerManager>()
                    ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Neuma:ListenTogether")
                    ?.also { wakeLock = it }
                    ?: return
            // acquire(timeout) on a held lock does not extend it, so release first to restart the timeout.
            if (lock.isHeld) lock.release()
            lock.acquire(WAKE_LOCK_TIMEOUT_MS)
            log(LogLevel.DEBUG, "Wake lock acquired")
        }

        @Synchronized
        private fun releaseWakeLock() {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
                log(LogLevel.DEBUG, "Wake lock released")
            }
        }

        private fun ensureNotificationChannel() {
            try {
                val nm = context.getSystemService(NotificationManager::class.java)
                val existing = nm?.getNotificationChannel(NOTIFICATION_CHANNEL_ID)
                if (existing == null) {
                    val channel =
                        NotificationChannel(
                            NOTIFICATION_CHANNEL_ID,
                            context.getString(R.string.listen_together_notification_channel_name),
                            NotificationManager.IMPORTANCE_HIGH,
                        )
                    channel.description = context.getString(R.string.listen_together_notification_channel_desc)
                    nm?.createNotificationChannel(channel)
                }
            } catch (e: Exception) {
                log(LogLevel.WARNING, "Failed to create notification channel", e.message)
            }
        }

        @RequiresPermission(Manifest.permission.POST_NOTIFICATIONS)
        private fun showJoinRequestNotification(payload: JoinRequestPayload) {
            val notifId = (System.currentTimeMillis() % Int.MAX_VALUE).toInt()
            joinRequestNotifications[payload.userId] = notifId

            val approveIntent =
                Intent(context, ListenTogetherActionReceiver::class.java).apply {
                    action = ACTION_APPROVE_JOIN
                    putExtra(EXTRA_USER_ID, payload.userId)
                    putExtra(EXTRA_NOTIFICATION_ID, notifId)
                }
            val rejectIntent =
                Intent(context, ListenTogetherActionReceiver::class.java).apply {
                    action = ACTION_REJECT_JOIN
                    putExtra(EXTRA_USER_ID, payload.userId)
                    putExtra(EXTRA_NOTIFICATION_ID, notifId)
                }

            val approvePI =
                PendingIntent.getBroadcast(
                    context,
                    payload.userId.hashCode(),
                    approveIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            val rejectPI =
                PendingIntent.getBroadcast(
                    context,
                    payload.userId.hashCode().inv(),
                    rejectIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )

            val content = context.getString(R.string.listen_together_join_request_notification, payload.username)

            val builder =
                NotificationCompat
                    .Builder(context, NOTIFICATION_CHANNEL_ID)
                    .setSmallIcon(R.drawable.group)
                    .setContentTitle(context.getString(R.string.listen_together))
                    .setContentText(content)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setAutoCancel(true)
                    .addAction(0, context.getString(R.string.lt_let_in), approvePI)
                    .addAction(0, context.getString(R.string.lt_decline), rejectPI)

            NotificationManagerCompat.from(context).notify(notifId, builder.build())
        }

        @RequiresPermission(Manifest.permission.POST_NOTIFICATIONS)
        private fun showSuggestionNotification(payload: SuggestionReceivedPayload) {
            val notifId = (System.currentTimeMillis() % Int.MAX_VALUE).toInt()
            suggestionNotifications[payload.suggestionId] = notifId

            val approveIntent =
                Intent(context, ListenTogetherActionReceiver::class.java).apply {
                    action = ACTION_APPROVE_SUGGESTION
                    putExtra(EXTRA_SUGGESTION_ID, payload.suggestionId)
                    putExtra(EXTRA_NOTIFICATION_ID, notifId)
                }
            val rejectIntent =
                Intent(context, ListenTogetherActionReceiver::class.java).apply {
                    action = ACTION_REJECT_SUGGESTION
                    putExtra(EXTRA_SUGGESTION_ID, payload.suggestionId)
                    putExtra(EXTRA_NOTIFICATION_ID, notifId)
                }

            val approvePI =
                PendingIntent.getBroadcast(
                    context,
                    payload.suggestionId.hashCode(),
                    approveIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            val rejectPI =
                PendingIntent.getBroadcast(
                    context,
                    payload.suggestionId.hashCode().inv(),
                    rejectIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )

            val content = context.getString(R.string.listen_together_suggestion_received, payload.fromUsername, payload.trackInfo.title)

            val builder =
                NotificationCompat
                    .Builder(context, NOTIFICATION_CHANNEL_ID)
                    .setSmallIcon(R.drawable.group)
                    .setContentTitle(context.getString(R.string.listen_together))
                    .setContentText(content)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setAutoCancel(true)
                    .addAction(0, context.getString(R.string.lt_add), approvePI)
                    .addAction(0, context.getString(R.string.lt_skip_it), rejectPI)

            NotificationManagerCompat.from(context).notify(notifId, builder.build())
        }

        private fun dismissJoinRequestNotification(userId: String) {
            joinRequestNotifications.remove(userId)?.let { NotificationManagerCompat.from(context).cancel(it) }
        }

        private fun dismissSuggestionNotification(suggestionId: String) {
            suggestionNotifications.remove(suggestionId)?.let { NotificationManagerCompat.from(context).cancel(it) }
        }

        private fun dismissAllNotifications() {
            joinRequestNotifications.keys.toList().forEach(::dismissJoinRequestNotification)
            suggestionNotifications.keys.toList().forEach(::dismissSuggestionNotification)
        }

        /** The server refused the upgrade because the daily budget is spent; retrying today is pointless. */
        private fun enterBusyState() {
            val busy = ListenTogetherAvailability.Busy(DailyLimitPolicy.nextResetEpochMs(System.currentTimeMillis()))
            log(LogLevel.WARNING, "Server busy", "Retry after ${busy.retryAtEpochMs}")
            _availability.value = busy
            closeSocket(null)
            _connectionState.value = ConnectionState.ERROR
            pendingAction = null
            inFlightJoin = null
            _roomRequest.value = null
            emitEvent(ListenTogetherEvent.ConnectionError(busy.message(context)))
        }

        /** A join that was waiting for approval is sent again on the next socket. */
        private fun rearmInFlightJoin() {
            val join = inFlightJoin ?: return
            inFlightJoin = null
            if (pendingAction == null) pendingAction = join
            if (_roomState.value == null) _roomRequest.value = RoomRequest.Joining(join.roomCode, awaitingApproval = false)
        }

        private fun handleDisconnect() {
            rearmInFlightJoin()
            stopClockSync()
            serverClock.reset()
            webSocket = null

            // Room state is kept: the session may still be resumed.
            _connectionState.value = ConnectionState.DISCONNECTED
            _pendingJoinRequests.value = emptyList()
            _bufferingUsers.value = emptyList()

            if (shouldReconnect()) {
                log(LogLevel.INFO, "Connection lost, will attempt to reconnect")
                handleConnectionFailure(Exception("Connection lost"))
            } else {
                inFlightJoin = null
                _roomRequest.value = null
                emitEvent(ListenTogetherEvent.Disconnected)
            }
        }

        private fun handleConnectionFailure(t: Throwable) {
            rearmInFlightJoin()
            stopClockSync()
            webSocket = null

            if (!shouldReconnect()) {
                _connectionState.value = ConnectionState.ERROR
                _roomRequest.value = null
                emitEvent(ListenTogetherEvent.ConnectionError(string(R.string.listen_together_connection_failed)))
                return
            }

            if (!isNetworkAvailable) {
                // observeNetworkChanges() reconnects once the network is back.
                log(LogLevel.WARNING, "Connection failure, waiting for network", t.message)
                _connectionState.value = ConnectionState.DISCONNECTED
                return
            }

            if (reconnectAttempts < MAX_RECONNECT_ATTEMPTS) {
                val attempt = ++reconnectAttempts
                _connectionState.value = ConnectionState.RECONNECTING
                val delayMs = calculateBackoffDelay(attempt)
                log(
                    LogLevel.INFO,
                    "Attempting reconnect",
                    "Attempt $attempt/$MAX_RECONNECT_ATTEMPTS, waiting ${delayMs / 1000}s, reason: ${t.message}",
                )
                emitEvent(ListenTogetherEvent.Reconnecting(attempt, MAX_RECONNECT_ATTEMPTS))
                reconnectJob?.cancel()
                reconnectJob =
                    scope.launch {
                        delay(delayMs)
                        if (_connectionState.value == ConnectionState.RECONNECTING) reopenSocket()
                    }
                return
            }

            _connectionState.value = ConnectionState.ERROR
            releaseWakeLock()
            if (sessionToken != null) {
                // The session is kept so a manual retry within the grace period can still resume it.
                log(LogLevel.ERROR, "Reconnection failed", "Max attempts reached, session preserved")
                emitEvent(
                    ListenTogetherEvent.ConnectionError(
                        string(R.string.listen_together_connection_failed_after_attempts, MAX_RECONNECT_ATTEMPTS),
                    ),
                )
            } else {
                clearRoomSession()
                emitEvent(ListenTogetherEvent.ConnectionError(string(R.string.listen_together_connection_failed)))
            }
        }

        private fun handleMessage(data: ByteArray) {
            trace("Received message: ${data.size} bytes")

            try {
                val (msgType, payloadBytes) = codec.decode(data)

                when (msgType) {
                    MessageTypes.ROOM_CREATED -> {
                        val payload = codec.decodePayload(msgType, payloadBytes) as? RoomCreatedPayload ?: return
                        _userId.value = payload.userId
                        lastPlaybackRevision.set(0L)
                        sessionToken = payload.sessionToken
                        storedRoomCode = payload.roomCode
                        wasHost = true
                        sessionStartTime = System.currentTimeMillis()

                        _roomState.value =
                            RoomState(
                                roomCode = payload.roomCode,
                                hostId = payload.userId,
                                users = listOf(UserInfo(payload.userId, storedUsername.orEmpty(), true)),
                                isPlaying = false,
                                position = 0,
                                lastUpdate = System.currentTimeMillis(),
                                volume = 1f,
                            )
                        _role.value = RoomRole.HOST

                        savePersistedSession()
                        acquireWakeLock()
                        log(LogLevel.INFO, "Room created", "Code: ${payload.roomCode}")
                        _roomRequest.value = null
                        emitEvent(ListenTogetherEvent.RoomCreated(payload.roomCode, payload.userId))
                    }

                    MessageTypes.JOIN_REQUEST -> {
                        val payload = codec.decodePayload(msgType, payloadBytes) as? JoinRequestPayload ?: return

                        if (isUserBlocked(payload.username)) {
                            log(LogLevel.INFO, "Join request from blocked user ignored", "User: ${payload.username}")
                            rejectJoin(payload.userId, ListenTogetherReasons.BLOCKED)
                            return
                        }

                        _pendingJoinRequests.update { requests -> requests.filter { it.userId != payload.userId } + payload }
                        log(LogLevel.INFO, "Join request received", "User: ${payload.username}")

                        if (_role.value == RoomRole.HOST) {
                            if (context.dataStore.get(ListenTogetherAutoApprovalKey, false)) {
                                log(LogLevel.INFO, "Auto-approving join request", "User: ${payload.username}")
                                approveJoin(payload.userId)
                            } else if (ActivityCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                                PackageManager.PERMISSION_GRANTED
                            ) {
                                showJoinRequestNotification(payload)
                            }
                        }
                        emitEvent(ListenTogetherEvent.JoinRequestReceived(payload.userId, payload.username))
                    }

                    MessageTypes.JOIN_APPROVED -> {
                        val payload = codec.decodePayload(msgType, payloadBytes) as? JoinApprovedPayload ?: return
                        inFlightJoin = null
                        _userId.value = payload.userId
                        sessionToken = payload.sessionToken
                        storedRoomCode = payload.roomCode
                        wasHost = false
                        sessionStartTime = System.currentTimeMillis()

                        _roomState.value = payload.state
                        _role.value = RoomRole.GUEST
                        _roomRequest.value = null
                        lastPlaybackRevision.set(payload.state.revision)

                        savePersistedSession()
                        acquireWakeLock()
                        log(LogLevel.INFO, "Joined room", "Code: ${payload.roomCode}")
                        emitEvent(ListenTogetherEvent.JoinApproved(payload.roomCode, payload.userId, payload.state))
                    }

                    MessageTypes.JOIN_REJECTED -> {
                        val payload = codec.decodePayload(msgType, payloadBytes) as? JoinRejectedPayload ?: return
                        log(LogLevel.WARNING, "Join rejected", payload.reason)
                        // Without a room there is nothing to keep the socket open for.
                        closeSocket("Join rejected")
                        clearRoomSession()
                        emitEvent(ListenTogetherEvent.JoinRejected(payload.reason))
                    }

                    MessageTypes.USER_JOINED -> {
                        val payload = codec.decodePayload(msgType, payloadBytes) as? UserJoinedPayload ?: return
                        _roomState.update { state ->
                            state?.copy(users = state.users.filter { it.userId != payload.userId } + UserInfo(payload.userId, payload.username, false))
                        }
                        _pendingJoinRequests.update { requests -> requests.filter { it.userId != payload.userId } }
                        dismissJoinRequestNotification(payload.userId)

                        log(LogLevel.INFO, "User joined", payload.username)
                        emitEvent(ListenTogetherEvent.UserJoined(payload.userId, payload.username))
                    }

                    MessageTypes.USER_LEFT -> {
                        val payload = codec.decodePayload(msgType, payloadBytes) as? UserLeftPayload ?: return
                        _roomState.update { state -> state?.copy(users = state.users.filter { it.userId != payload.userId }) }
                        _pendingJoinRequests.update { requests -> requests.filter { it.userId != payload.userId } }
                        log(LogLevel.INFO, "User left", payload.username)
                        emitEvent(ListenTogetherEvent.UserLeft(payload.userId, payload.username))
                    }

                    MessageTypes.HOST_CHANGED -> {
                        val payload = codec.decodePayload(msgType, payloadBytes) as? HostChangedPayload ?: return
                        _roomState.update { state ->
                            state?.copy(
                                hostId = payload.newHostId,
                                users = state.users.map { it.copy(isHost = it.userId == payload.newHostId) },
                            )
                        }
                        val isNowHost = payload.newHostId == _userId.value
                        wasHost = isNowHost
                        _role.update { role ->
                            when {
                                isNowHost -> RoomRole.HOST
                                role == RoomRole.HOST -> RoomRole.GUEST
                                else -> role
                            }
                        }
                        if (!isNowHost) _pendingSuggestions.value = emptyList()
                        savePersistedSession()
                        log(LogLevel.INFO, "Host changed", "New host: ${payload.newHostName}")
                        emitEvent(ListenTogetherEvent.HostChanged(payload.newHostId, payload.newHostName))
                    }

                    MessageTypes.KICKED -> {
                        val payload = codec.decodePayload(msgType, payloadBytes) as? KickedPayload ?: return
                        log(LogLevel.WARNING, "Kicked from room", payload.reason)
                        closeSocket("Kicked")
                        clearRoomSession()
                        emitEvent(ListenTogetherEvent.Kicked(payload.reason))
                    }

                    MessageTypes.SYNC_PLAYBACK -> {
                        val payload = codec.decodePayload(msgType, payloadBytes) as? PlaybackActionPayload ?: return
                        if (!acceptPlaybackRevision(payload.revision)) {
                            trace("Discarding stale playback event, revision ${payload.revision}")
                            return
                        }
                        trace("Playback sync: ${payload.action}")
                        _roomState.update { it?.withPlaybackAction(payload) }
                        emitEvent(ListenTogetherEvent.PlaybackSync(payload))
                    }

                    MessageTypes.BUFFER_WAIT -> {
                        val payload = codec.decodePayload(msgType, payloadBytes) as? BufferWaitPayload ?: return
                        _bufferingUsers.value = payload.waitingFor
                        trace("Waiting for ${payload.waitingFor.size} users to buffer")
                        emitEvent(ListenTogetherEvent.BufferWait(payload.trackId, payload.waitingFor))
                    }

                    MessageTypes.BUFFER_COMPLETE -> {
                        val payload = codec.decodePayload(msgType, payloadBytes) as? BufferCompletePayload ?: return
                        _bufferingUsers.value = emptyList()
                        log(LogLevel.INFO, "All users buffered", "Track: ${payload.trackId}")
                        emitEvent(ListenTogetherEvent.BufferComplete(payload.trackId))
                    }

                    MessageTypes.SYNC_STATE -> {
                        val payload = codec.decodePayload(msgType, payloadBytes) as? SyncStatePayload ?: return
                        if (!acceptPlaybackRevision(payload.revision)) {
                            trace("Discarding stale sync state, revision ${payload.revision}")
                            return
                        }
                        _roomState.update { state ->
                            state?.copy(
                                currentTrack = payload.currentTrackOrNull,
                                isPlaying = payload.isPlaying,
                                position = payload.position,
                                lastUpdate = payload.lastUpdate,
                                volume = payload.volume,
                                queue = payload.queue ?: state.queue,
                                revision = maxOf(state.revision, payload.revision),
                            )
                        }
                        log(LogLevel.INFO, "Sync state received", "Playing: ${payload.isPlaying}, Position: ${payload.position}")
                        emitEvent(ListenTogetherEvent.SyncStateReceived(payload))
                    }

                    MessageTypes.SUGGESTION_RECEIVED -> {
                        val payload = codec.decodePayload(msgType, payloadBytes) as? SuggestionReceivedPayload ?: return
                        if (_role.value != RoomRole.HOST) return
                        if (isUserBlocked(payload.fromUsername)) {
                            log(LogLevel.INFO, "Suggestion from blocked user ignored", "User: ${payload.fromUsername}")
                            return
                        }

                        log(LogLevel.INFO, "Suggestion received", "${payload.fromUsername}: ${payload.trackInfo.title}")
                        if (context.dataStore.get(ListenTogetherAutoApproveSuggestionsKey, false)) {
                            log(LogLevel.INFO, "Auto-approving suggestion", "${payload.fromUsername}: ${payload.trackInfo.title}")
                            approveSuggestion(payload.suggestionId)
                        } else {
                            _pendingSuggestions.update { suggestions -> suggestions + payload }
                            if (ActivityCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                                PackageManager.PERMISSION_GRANTED
                            ) {
                                showSuggestionNotification(payload)
                            }
                        }
                    }

                    MessageTypes.SUGGESTION_APPROVED -> {
                        val payload = codec.decodePayload(msgType, payloadBytes) as? SuggestionApprovedPayload ?: return
                        log(LogLevel.INFO, "Suggestion approved", payload.trackInfo.title)
                        _pendingSuggestions.update { suggestions -> suggestions.filter { it.suggestionId != payload.suggestionId } }
                        dismissSuggestionNotification(payload.suggestionId)
                        if (_role.value == RoomRole.GUEST) {
                            settleOwnSuggestion(payload.trackInfo.id, OwnSuggestion.Outcome.ADDED)
                            emitEvent(ListenTogetherEvent.SuggestionApproved(payload.trackInfo.title))
                        }
                    }

                    MessageTypes.SUGGESTION_REJECTED -> {
                        val payload = codec.decodePayload(msgType, payloadBytes) as? SuggestionRejectedPayload ?: return
                        log(LogLevel.WARNING, "Suggestion rejected", payload.reasonOrNull.orEmpty())
                        _pendingSuggestions.update { suggestions -> suggestions.filter { it.suggestionId != payload.suggestionId } }
                        dismissSuggestionNotification(payload.suggestionId)
                        if (_role.value == RoomRole.GUEST) {
                            // The payload only names the suggestion id, which guests never learn.
                            val trackId =
                                ListenTogetherReasons.declinedSuggestionTrackId(payload.reasonOrNull)
                                    ?: _ownSuggestions.value
                                        .singleOrNull { it.outcome == OwnSuggestion.Outcome.PENDING }
                                        ?.track
                                        ?.id
                            val title = trackId?.let { settleOwnSuggestion(it, OwnSuggestion.Outcome.NOT_ADDED) }
                            emitEvent(ListenTogetherEvent.SuggestionRejected(title))
                        }
                    }

                    MessageTypes.ERROR -> {
                        val payload = codec.decodePayload(msgType, payloadBytes) as? ErrorPayload ?: return
                        log(LogLevel.ERROR, "Server error", "${payload.code}: ${payload.message}")
                        val failure = handleServerError(payload)
                        emitEvent(ListenTogetherEvent.ServerError(payload.code, payload.message, failure))
                    }

                    MessageTypes.PONG -> {
                        val payload = codec.decodePayload(msgType, payloadBytes) as? PongPayload ?: return
                        val firstSample =
                            serverClock.recordPong(
                                payload.clientTime,
                                payload.serverReceiveTime,
                                payload.serverSendTime,
                            )
                        if (firstSample && _role.value == RoomRole.GUEST) requestSync()
                    }

                    MessageTypes.RECONNECTED -> {
                        val payload = codec.decodePayload(msgType, payloadBytes) as? ReconnectedPayload ?: return
                        _userId.value = payload.userId
                        _roomState.value = payload.state
                        _role.value = if (payload.isHost) RoomRole.HOST else RoomRole.GUEST
                        _roomRequest.value = null
                        lastPlaybackRevision.set(payload.state.revision)
                        storedRoomCode = payload.roomCode

                        wasHost = payload.isHost
                        sessionStartTime = System.currentTimeMillis()
                        savePersistedSession()
                        reconnectAttempts = 0

                        acquireWakeLock()
                        log(LogLevel.INFO, "Reconnected to room", "Code: ${payload.roomCode}, isHost: ${payload.isHost}")
                        emitEvent(ListenTogetherEvent.Reconnected(payload.roomCode, payload.userId, payload.state, payload.isHost))
                    }

                    MessageTypes.USER_RECONNECTED -> {
                        val payload = codec.decodePayload(msgType, payloadBytes) as? UserReconnectedPayload ?: return
                        setUserConnected(payload.userId, connected = true)
                        log(LogLevel.INFO, "User reconnected", payload.username)
                        emitEvent(ListenTogetherEvent.UserReconnected(payload.userId, payload.username))
                    }

                    MessageTypes.USER_DISCONNECTED -> {
                        val payload = codec.decodePayload(msgType, payloadBytes) as? UserDisconnectedPayload ?: return
                        setUserConnected(payload.userId, connected = false)
                        log(LogLevel.INFO, "User temporarily disconnected", payload.username)
                        emitEvent(ListenTogetherEvent.UserDisconnected(payload.userId, payload.username))
                    }

                    else -> {
                        log(LogLevel.WARNING, "Unknown message type", msgType)
                    }
                }
            } catch (e: Exception) {
                log(LogLevel.ERROR, "Error parsing message", e.message)
            }
        }

        private fun setUserConnected(
            userId: String,
            connected: Boolean,
        ) {
            _roomState.update { state ->
                state?.copy(users = state.users.map { user -> if (user.userId == userId) user.copy(isConnected = connected) else user })
            }
        }

        /** Records the outcome of the guest's own suggestion of [trackId] and returns its title, if it was ours. */
        private fun settleOwnSuggestion(
            trackId: String,
            outcome: OwnSuggestion.Outcome,
        ): String? {
            var title: String? = null
            _ownSuggestions.update { suggestions ->
                suggestions.map { suggestion ->
                    if (suggestion.track.id == trackId && suggestion.outcome == OwnSuggestion.Outcome.PENDING) {
                        title = suggestion.track.title
                        suggestion.copy(outcome = outcome)
                    } else {
                        suggestion
                    }
                }
            }
            return title
        }

        /** Returns the failure when [payload] ended the create or join in flight. */
        private fun handleServerError(payload: ErrorPayload): RoomRequestFailure? {
            when (payload.code) {
                "session_not_found" -> {
                    // The server no longer knows the session (grace period over or server restarted).
                    val roomCode = storedRoomCode
                    val username = storedUsername ?: savedUsername()
                    val wasGuest = !wasHost
                    closeSocket("Session not found")
                    clearRoomSession()
                    // A guest can ask to join again; a host's room is gone with its session.
                    if (wasGuest && roomCode != null && username != null) {
                        log(LogLevel.WARNING, "Session expired on server", "Rejoining room $roomCode")
                        joinRoom(roomCode, username)
                    }
                }

                "room_not_found" -> {
                    val wasJoining = inFlightJoin != null || pendingAction is PendingAction.JoinRoom
                    closeSocket("Room not found")
                    clearRoomSession()
                    if (wasJoining) emitEvent(ListenTogetherEvent.JoinRejected(string(R.string.listen_together_room_not_found), roomNotFound = true))
                }

                else -> {
                    val request = _roomRequest.value?.takeIf { _roomState.value == null } ?: return null
                    val failure = roomRequestFailure(payload.code, request) ?: return null
                    // Otherwise the attempt would wait for the start screen's timeout and read as a connection problem.
                    closeSocket("Room request failed: ${payload.code}")
                    clearRoomSession()
                    return failure
                }
            }
            return null
        }

        private fun sendMessage(
            type: String,
            payload: MessageLite?,
        ) {
            try {
                val data = codec.encode(type, payload)
                trace("Sending message: $type")
                val sent = webSocket?.send(okio.ByteString.of(*data)) ?: false
                if (!sent) log(LogLevel.ERROR, "Failed to send message", type)
            } catch (e: Exception) {
                log(LogLevel.ERROR, "Error encoding message", "$type: ${e.message}")
            }
        }

        private fun sendMessageNoPayload(type: String) {
            sendMessage(type, null)
        }

        // Public API methods

        /** Starts a new session for [action], replacing any previous one, and opens its socket. */
        private fun startRoomFlow(
            action: PendingAction,
            username: String,
        ) {
            sessionApplyGeneration.incrementAndGet()
            closeSocket(null)
            clearRoomSession()
            storedUsername = username
            pendingAction = action
            _roomRequest.value =
                when (action) {
                    is PendingAction.CreateRoom -> RoomRequest.Creating
                    is PendingAction.JoinRoom -> RoomRequest.Joining(action.roomCode, awaitingApproval = false)
                }
            openSocket((action as? PendingAction.JoinRoom)?.roomCode)
        }

        /**
         * Create a new listening room, opening a socket for it.
         */
        fun createRoom(username: String) {
            if (rejectIfBusy()) return
            log(LogLevel.INFO, "Create room requested")
            startRoomFlow(PendingAction.CreateRoom(username), username)
        }

        /**
         * Join an existing room, opening a socket for it.
         */
        fun joinRoom(
            roomCode: String,
            username: String,
        ) {
            val code = RoomCodes.normalize(roomCode)
            if (code == null) {
                log(LogLevel.WARNING, "Invalid room code", roomCode)
                emitEvent(ListenTogetherEvent.JoinRejected(string(R.string.invalid_room_code), roomNotFound = true))
                return
            }
            if (rejectIfBusy()) return
            log(LogLevel.INFO, "Join room requested", code)
            startRoomFlow(PendingAction.JoinRoom(code, username), username)
        }

        /**
         * Leave the current room and close the socket.
         */
        fun leaveRoom() {
            sendMessageNoPayload(MessageTypes.LEAVE_ROOM)
            closeSocket("Left room")
            clearRoomSession()
            storedUsername = null
        }

        /**
         * Approve a join request (host only)
         */
        fun approveJoin(userId: String) {
            if (_role.value != RoomRole.HOST) {
                log(LogLevel.ERROR, "Cannot approve join", "Not host")
                return
            }
            sendMessage(MessageTypes.APPROVE_JOIN, ApproveJoinPayload(userId))
            dismissJoinRequestNotification(userId)
        }

        /**
         * Reject a join request (host only)
         */
        fun rejectJoin(
            userId: String,
            reason: String? = null,
        ) {
            if (_role.value != RoomRole.HOST) {
                log(LogLevel.ERROR, "Cannot reject join", "Not host")
                return
            }
            sendMessage(MessageTypes.REJECT_JOIN, RejectJoinPayload(userId, reason))
            _pendingJoinRequests.update { requests -> requests.filter { it.userId != userId } }
            dismissJoinRequestNotification(userId)
        }

        /**
         * Kick a user from the room (host only). [reason] is shown to the kicked user as-is.
         */
        fun kickUser(
            userId: String,
            reason: String? = null,
        ) {
            if (_role.value != RoomRole.HOST) {
                log(LogLevel.ERROR, "Cannot kick user", "Not host")
                return
            }
            sendMessage(MessageTypes.KICK_USER, KickUserPayload(userId, reason))
        }

        /**
         * Transfer host role to another user (host only)
         */
        fun transferHost(newHostId: String) {
            if (_role.value != RoomRole.HOST) {
                log(LogLevel.ERROR, "Cannot transfer host", "Not host")
                return
            }
            sendMessage(MessageTypes.TRANSFER_HOST, TransferHostPayload(newHostId))
        }

        /**
         * Send a playback action (host only)
         */
        fun sendPlaybackAction(
            action: String,
            trackId: String? = null,
            position: Long? = null,
            trackInfo: TrackInfo? = null,
            insertNext: Boolean? = null,
            queue: List<TrackInfo>? = null,
            queueTitle: String? = null,
            volume: Float? = null,
        ) {
            if (_role.value != RoomRole.HOST) {
                log(LogLevel.ERROR, "Cannot control playback", "Not host")
                return
            }
            val payload =
                PlaybackActionPayload(
                    action,
                    trackId,
                    position,
                    trackInfo,
                    insertNext,
                    queue,
                    queueTitle,
                    volume,
                    capturedAtServerTime =
                        serverTimeNow().takeIf {
                            position != null &&
                                (action == PlaybackActions.PLAY || action == PlaybackActions.PAUSE || action == PlaybackActions.SEEK)
                        },
                )
            sendMessage(MessageTypes.PLAYBACK_ACTION, payload)
            // The server relays playback actions to everyone except the sender, so the host applies
            // its own action locally; otherwise the host's room screen never shows what it plays.
            val local = payload.toBuilder().setServerTime(serverTimeNow() ?: System.currentTimeMillis()).build()
            _roomState.update { state ->
                state?.withPlaybackAction(local)?.let { updated ->
                    val replacesQueue = action == PlaybackActions.CHANGE_TRACK || action == PlaybackActions.SYNC_QUEUE
                    if (replacesQueue && queue != null) updated.copy(queue = queue) else updated
                }
            }
        }

        /**
         * Signal that buffering is complete for the current track
         */
        fun sendBufferReady(trackId: String) {
            val sanitizedTrackId = trackId.trim()
            if (sanitizedTrackId.isEmpty()) {
                log(LogLevel.WARNING, "Skipping buffer ready", "Track ID is blank")
                return
            }
            sendMessage(MessageTypes.BUFFER_READY, BufferReadyPayload(sanitizedTrackId))
        }

        /**
         * Suggest a track to the host (guest only)
         */
        fun suggestTrack(trackInfo: TrackInfo) {
            if (!isInRoom) {
                log(LogLevel.ERROR, "Cannot suggest track", "Not in room")
                return
            }
            if (_role.value == RoomRole.HOST) {
                log(LogLevel.WARNING, "Host should not suggest tracks")
                return
            }
            sendMessage(MessageTypes.SUGGEST_TRACK, SuggestTrackPayload(trackInfo))
            _ownSuggestions.update { suggestions ->
                suggestions.filter { it.track.id != trackInfo.id } + OwnSuggestion(trackInfo, OwnSuggestion.Outcome.PENDING)
            }
            emitEvent(ListenTogetherEvent.SuggestionSent(trackInfo.title))
        }

        /**
         * Approve a suggestion (host only)
         */
        fun approveSuggestion(suggestionId: String) {
            if (_role.value != RoomRole.HOST) {
                log(LogLevel.ERROR, "Cannot approve suggestion", "Not host")
                return
            }
            sendMessage(MessageTypes.APPROVE_SUGGESTION, ApproveSuggestionPayload(suggestionId))
            _pendingSuggestions.update { suggestions -> suggestions.filter { it.suggestionId != suggestionId } }
            dismissSuggestionNotification(suggestionId)
        }

        /**
         * Reject a suggestion (host only)
         */
        fun rejectSuggestion(
            suggestionId: String,
            reason: String? = null,
        ) {
            if (_role.value != RoomRole.HOST) {
                log(LogLevel.ERROR, "Cannot reject suggestion", "Not host")
                return
            }
            sendMessage(MessageTypes.REJECT_SUGGESTION, RejectSuggestionPayload(suggestionId, reason))
            _pendingSuggestions.update { suggestions -> suggestions.filter { it.suggestionId != suggestionId } }
            dismissSuggestionNotification(suggestionId)
        }

        /**
         * Request current playback state from server (for guest re-sync)
         */
        fun requestSync() {
            if (_roomState.value == null) {
                log(LogLevel.ERROR, "Cannot request sync", "Not in room")
                return
            }
            log(LogLevel.INFO, "Requesting sync state from server")
            sendMessageNoPayload(MessageTypes.REQUEST_SYNC)
        }

        /**
         * Block a user permanently (internal list). Prevents their join requests and suggestions from appearing.
         */
        fun blockUser(username: String) {
            val blocked = _blockedUsernames.updateAndGet { it + username }
            _pendingJoinRequests.update { requests -> requests.filter { it.username !in blocked } }
            _pendingSuggestions.update { suggestions -> suggestions.filter { it.fromUsername !in blocked } }
            scope.launch { saveBlockedUsernames() }
            log(LogLevel.INFO, "User blocked", username)
        }

        /**
         * Unblock a previously blocked user
         */
        fun unblockUser(username: String) {
            _blockedUsernames.update { it - username }
            scope.launch { saveBlockedUsernames() }
            log(LogLevel.INFO, "User unblocked", username)
        }

        /**
         * Check if a user is blocked
         */
        fun isUserBlocked(username: String): Boolean = username in _blockedUsernames.value

        /**
         * Check if currently in a room
         */
        val isInRoom: Boolean
            get() = _roomState.value != null

        /**
         * Check if current user is host
         */
        val isHost: Boolean
            get() = _role.value == RoomRole.HOST

        /**
         * Force a fresh socket for the current session or pending room action (manual recovery).
         */
        fun forceReconnect() {
            if (!shouldReconnect()) {
                log(LogLevel.DEBUG, "Nothing to reconnect")
                return
            }
            if (rejectIfBusy()) return
            log(LogLevel.INFO, "Forcing reconnection to server")
            reconnectAttempts = 0
            reopenSocket()
        }

        /**
         * Check if there's a persisted session available for recovery
         */
        val hasPersistedSession: Boolean
            get() = sessionToken != null && storedRoomCode != null

        /**
         * Get the persisted room code if available
         */
        fun getPersistedRoomCode(): String? = storedRoomCode

        /**
         * Get current session age in milliseconds
         */
        fun getSessionAge(): Long =
            if (sessionStartTime > 0) {
                System.currentTimeMillis() - sessionStartTime
            } else {
                0L
            }
    }
