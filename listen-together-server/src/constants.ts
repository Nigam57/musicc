// Neuma Listen Together server.
// Port of MetrolistGroup/metroserver (https://github.com/MetrolistGroup/metroserver),
// licensed under GPL-3.0. See LICENSE in this directory.

export const SERVER_VERSION = "1.0.0";

/** Room code alphabet: no 0/O/1/I/L. */
export const ROOM_CODE_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
export const ROOM_CODE_LENGTH = 6;
export const ROOM_CODE_PATTERN = /^[A-HJKMNP-Z2-9]{6}$/;

export const ANDROID_PACKAGE = "com.neuma.app";
export const ANDROID_CERT_SHA256 =
  "BA:E7:75:08:15:8E:E6:0E:F0:E1:53:4F:29:B9:58:55:2F:10:C8:0A:1A:31:38:9F:65:37:0D:84:60:86:8F:48";
export const RELEASES_URL = "https://github.com/Nigam57/musicc/releases/latest";

// Limits (contract v1).
export const MAX_MEMBERS_PER_ROOM = 100;
export const MAX_PENDING_JOINS = 100;
export const MAX_PENDING_SUGGESTIONS = 100;
export const MAX_SUGGESTIONS_PER_USER = 10;
export const MAX_NOTICES_PER_USER = 10;
// Mobile carriers (CGNAT) and campus Wi-Fi put many people behind one address, so this only
// stops runaway scripts rather than rationing normal use.
export const ROOM_CREATES_PER_IP = 120;
export const ROOM_CREATE_WINDOW_MS = 60 * 60 * 1000;
export const MESSAGE_RATE_WINDOW_MS = 10_000;
export const MAX_MESSAGES_PER_WINDOW = 30;
/** Rate-limit windows exceeded in a row before the socket is closed. */
export const MAX_RATE_STRIKES = 3;
export const MAX_MESSAGE_BYTES = 512 * 1024;
export const MAX_USERNAME_CHARS = 32;
export const MAX_QUEUE_TRACKS = 1000;
export const MAX_QUEUE_BYTES = 200 * 1024;
export const MAX_TRACK_ID_LENGTH = 200;
export const MAX_TRACK_TITLE_LENGTH = 200;
export const MAX_TRACK_ARTIST_LENGTH = 200;
export const MAX_TRACK_URL_LENGTH = 2048;
export const MAX_REASON_LENGTH = 200;
export const MAX_TRACK_DURATION_MS = 24 * 60 * 60 * 1000;

// Timeouts.
export const HOST_FAILOVER_MS = 30_000;
export const RECONNECT_GRACE_MS = 10 * 60 * 1000;
export const EMPTY_ROOM_TTL_MS = 10 * 60 * 1000;
export const BUFFER_BARRIER_TIMEOUT_MS = 10_000;
export const SYNC_RESPONSE_INTERVAL_MS = 1000;
export const MAX_ACTION_TRANSIT_COMPENSATION_MS = 30_000;
/**
 * Playback-only changes (play/pause/seek/track change/anchor refresh) live in
 * socket attachments; the room row is checkpointed at most this often for them.
 */
export const CHECKPOINT_INTERVAL_MS = 15 * 60 * 1000;

// WebSocket close codes.
export const CLOSE_BAD_REQUEST = 4000;
export const CLOSE_KICKED = 4003;
export const CLOSE_ROOM_NOT_FOUND = 4004;
export const CLOSE_REPLACED = 4009;
export const CLOSE_ROOM_CLOSED = 4010;
export const CLOSE_POLICY = 1008;
export const CLOSE_SERVER_ERROR = 1011;

export const MessageTypes = {
  CREATE_ROOM: "create_room",
  JOIN_ROOM: "join_room",
  LEAVE_ROOM: "leave_room",
  APPROVE_JOIN: "approve_join",
  REJECT_JOIN: "reject_join",
  PLAYBACK_ACTION: "playback_action",
  BUFFER_READY: "buffer_ready",
  KICK_USER: "kick_user",
  TRANSFER_HOST: "transfer_host",
  PING: "ping",
  REQUEST_SYNC: "request_sync",
  RECONNECT: "reconnect",
  SUGGEST_TRACK: "suggest_track",
  APPROVE_SUGGESTION: "approve_suggestion",
  REJECT_SUGGESTION: "reject_suggestion",
  CLIENT_CAPABILITIES: "client_capabilities",
  ROOM_CREATED: "room_created",
  JOIN_REQUEST: "join_request",
  JOIN_APPROVED: "join_approved",
  JOIN_REJECTED: "join_rejected",
  USER_JOINED: "user_joined",
  USER_LEFT: "user_left",
  SYNC_PLAYBACK: "sync_playback",
  BUFFER_WAIT: "buffer_wait",
  BUFFER_COMPLETE: "buffer_complete",
  ERROR: "error",
  PONG: "pong",
  HOST_CHANGED: "host_changed",
  KICKED: "kicked",
  SYNC_STATE: "sync_state",
  RECONNECTED: "reconnected",
  USER_RECONNECTED: "user_reconnected",
  USER_DISCONNECTED: "user_disconnected",
  SUGGESTION_RECEIVED: "suggestion_received",
  SUGGESTION_APPROVED: "suggestion_approved",
  SUGGESTION_REJECTED: "suggestion_rejected",
  SERVER_CAPABILITIES: "server_capabilities",
} as const;

export const Actions = {
  PLAY: "play",
  PAUSE: "pause",
  SEEK: "seek",
  SKIP_NEXT: "skip_next",
  SKIP_PREV: "skip_prev",
  CHANGE_TRACK: "change_track",
  QUEUE_ADD: "queue_add",
  QUEUE_REMOVE: "queue_remove",
  QUEUE_CLEAR: "queue_clear",
  SYNC_QUEUE: "sync_queue",
  SET_VOLUME: "set_volume",
} as const;
