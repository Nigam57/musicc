/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.listentogether

/** Why the server turned down a create or join attempt; each has its own localized explanation. */
enum class RoomRequestFailure {
    ROOM_LIMIT,
    ROOM_FULL,
    TOO_MANY_PENDING,
    INVALID_NAME,
    SERVER_PROBLEM,
}

/**
 * Maps a server ERROR code received while [request] is in flight to the failure that ends it, or
 * null when the code does not end the attempt. room_not_found is handled separately as a declined
 * join. rate_limited only means the room-creation limit while creating; during a join it is the
 * per-socket message limit, which the join survives.
 */
internal fun roomRequestFailure(
    code: String,
    request: RoomRequest,
): RoomRequestFailure? =
    when (code) {
        "rate_limited" -> RoomRequestFailure.ROOM_LIMIT.takeIf { request == RoomRequest.Creating }
        "room_full" -> RoomRequestFailure.ROOM_FULL
        "too_many_pending" -> RoomRequestFailure.TOO_MANY_PENDING
        "invalid_username", "missing_username" -> RoomRequestFailure.INVALID_NAME
        "server_error", "bad_request" -> RoomRequestFailure.SERVER_PROBLEM
        else -> null
    }
